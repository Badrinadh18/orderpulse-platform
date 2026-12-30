package com.orderpulse.user_service.config;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import com.orderpulse.common.security.JwtTokenService;
import com.orderpulse.user_service.security.UserJwtAuthenticationFilter;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Core Spring Security configuration for {@code user-service}.
 *
 * <p>Reuses {@code common-security}'s {@link JwtTokenService}, disabled servlet
 * {@code FilterRegistrationBean}, and RFC 9457 {@code 401}/{@code 403} handlers,
 * while overriding the filter with {@link UserJwtAuthenticationFilter} so live
 * {@code user_db} account flags ({@code enabled}, {@code accountNonLocked}) are
 * enforced on every authenticated request.</p>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity // Enables @PreAuthorize / @PostAuthorize (prePostEnabled = true by default)
@RequiredArgsConstructor
public class SecurityConfig {

    /**
     * Endpoints accessible without a JWT token:
     * - /api/v1/auth/**                  : Registration, login, refresh, logout
     * - /swagger-ui/**, /v3/api-docs/**  : OpenAPI interactive documentation
     * - /actuator/health/**, info, prom  : Health probes, app info, Prometheus metrics
     */
    private static final String[] PUBLIC_ENDPOINTS = {
            "/api/v1/auth/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/api-docs/**",
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/info",
            "/actuator/prometheus"
    };

    // Loads User entities from user_db via CustomUserDetailsService
    private final UserDetailsService userDetailsService;

    // Auto-configured RFC 9457 ProblemDetail handlers from common-security
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final AccessDeniedHandler accessDeniedHandler;

    /**
     * Overrides common-security's default stateless filter so account lock/disable
     * changes in user_db take effect immediately. Returning JwtAuthenticationFilter
     * triggers @ConditionalOnMissingBean back-off and reuses its disabled
     * FilterRegistrationBean (prevents running twice in Tomcat).
     */
    @Bean
    public JwtAuthenticationFilter jwtAuthenticationFilter(JwtTokenService jwtTokenService) {
        return new UserJwtAuthenticationFilter(jwtTokenService, userDetailsService);
    }

    /**
     * Defines the stateless HTTP security filter chain applied to every incoming request.
     * Injects jwtAuthFilter as a method parameter to avoid a circular dependency with
     * the @Bean factory method above.
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtAuthenticationFilter jwtAuthFilter) throws Exception {
        return http
                // Stateless Bearer JWTs — disable CSRF and unused default login/logout mechanisms
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)

                // Never create or read HttpSession
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // Emit RFC 9457 ProblemDetail JSON for filter-chain 401 and 403 failures
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                )

                // URL-level authorization rules (evaluated strictly top-to-bottom)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        // hasRole("ADMIN") automatically checks for authority "ROLE_ADMIN"
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        // Managers and Admins share management endpoints
                        .requestMatchers("/api/v1/manager/**").hasAnyRole("MANAGER", "ADMIN")
                        // Every other endpoint requires a valid authenticated ACCESS JWT
                        .anyRequest().authenticated()
                )

                // Wire database-backed authentication provider for /api/v1/auth/login
                .authenticationProvider(authenticationProvider())

                // Run JWT validation BEFORE Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)

                .build();
    }

    /**
     * Verifies credentials during login via CustomUserDetailsService and BCrypt.
     * Spring Security 7 requires passing UserDetailsService to the constructor.
     */
    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    /**
     * Exposes AuthenticationManager so UserServiceImpl can authenticate login requests.
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }

    /**
     * BCrypt password hashing with cost factor 12 (2^12 = 4,096 rounds).
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}
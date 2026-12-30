package com.orderpulse.user_service.config;

import com.orderpulse.user_service.security.JwtAuthenticationFilter;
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
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Core Spring Security configuration for user-service.
 *
 * <p>Implements a stateless, JWT-based security model with:
 * <ul>
 *   <li>CSRF disabled (not needed for header-based Bearer JWTs)</li>
 *   <li>No HTTP sessions (every request is authenticated independently)</li>
 *   <li>3-tier Role-Based Access Control: ROLE_USER, ROLE_MANAGER, ROLE_ADMIN</li>
 *   <li>BCrypt password hashing with cost factor 12</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true) // Enables @PreAuthorize / @PostAuthorize on controller methods
@RequiredArgsConstructor
public class SecurityConfig {

    /**
     * Endpoints accessible without a JWT token.
     * - /api/v1/auth/**       : Registration, login, refresh token endpoints
     * - /swagger-ui/**, /v3/api-docs/** : OpenAPI interactive documentation
     * - /actuator/**          : Health checks, app info, and Prometheus metrics scraping
     */
    private static final String[] PUBLIC_ENDPOINTS = {
            "/api/v1/auth/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/api-docs/**",
            "/actuator/health",
            "/actuator/info",
            "/actuator/prometheus"
    };

    // Custom filter that extracts & validates the JWT from the Authorization header
    private final JwtAuthenticationFilter jwtAuthFilter;

    // Loads User entities from user_db (via UserRepository) during authentication
    private final UserDetailsService userDetailsService;

    /**
     * Defines the HTTP security filter chain applied to every incoming request.
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                // Disable CSRF since we use stateless Authorization: Bearer tokens, not session cookies
                .csrf(AbstractHttpConfigurer::disable)

                // Never create or use HttpSession on the server
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // URL-level authorization rules (evaluated strictly in top-to-bottom order)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        // hasRole("ADMIN") automatically checks for authority "ROLE_ADMIN"
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        // Managers and Admins can access management endpoints
                        .requestMatchers("/api/v1/manager/**").hasAnyRole("MANAGER", "ADMIN")
                        // Every other endpoint requires a valid authenticated JWT
                        .anyRequest().authenticated()
                )

                // Wire in our database-backed authentication provider
                .authenticationProvider(authenticationProvider())

                // Run JWT validation BEFORE Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)

                .build();
    }

    /**
     * Configures how Spring Security verifies user credentials during login:
     * fetches the user via UserDetailsService and checks the password via BCrypt.
     *
     * <p>Note: Spring Security 7 requires passing UserDetailsService to the constructor.
     */
    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    /**
     * Exposes the AuthenticationManager bean so AuthService can trigger authentication on login.
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }

    /**
     * Configures BCrypt password hashing with strength (cost factor) 12.
     * Strength 12 performs 2^12 (4,096) rounds—strong protection against brute-force attacks.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}
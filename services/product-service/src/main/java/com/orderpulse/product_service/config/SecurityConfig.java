package com.orderpulse.product_service.config;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Stateless, verify-only Spring Security configuration for {@code product-service}.
 *
 * <p>JWT validation, Redis logout-blacklist checks, disabled servlet auto-registration,
 * and RFC 9457 {@code 401}/{@code 403} {@code ProblemDetail} handlers are all
 * auto-configured by {@code common-security}. This class owns only the HTTP route
 * authorization rules for {@code product-service}.</p>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity // Enables @PreAuthorize / @PostAuthorize (prePostEnabled = true by default)
@RequiredArgsConstructor
public class SecurityConfig {

    // Infrastructure & OpenAPI documentation routes accessible without a JWT
    // (/actuator/metrics stays protected; matches user-service)
    private static final String[] PUBLIC_ENDPOINTS = {
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/api-docs/**",
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/info",
            "/actuator/prometheus"
    };

    // Storefront GET-only catalog routes (services enforce is_active = true on all public reads)
    private static final String[] PUBLIC_CATALOG_GET_ENDPOINTS = {
            "/api/v1/categories/**",
            "/api/v1/products/**"
    };

    // Auto-configured by CommonSecurityAutoConfiguration (single-pass filter + RFC 9457 handlers)
    private final JwtAuthenticationFilter jwtAuthFilter;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final AccessDeniedHandler accessDeniedHandler;

    /**
     * Defines the stateless HTTP security filter chain applied to every incoming request.
     * CORS is intentionally omitted here because it is centralized at {@code api-gateway}.
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                // Stateless Bearer JWTs — no session cookies, form logins, or HTTP Basic challenges
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)

                // Never create or read HttpSession
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // Shared RFC 9457 ProblemDetail handlers from common-security
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                )

                // URL-level authorization rules (evaluated strictly top-to-bottom)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        .requestMatchers(HttpMethod.GET, PUBLIC_CATALOG_GET_ENDPOINTS).permitAll()
                        // hasRole("ADMIN") checks authority "ROLE_ADMIN" (admin listings, soft-delete, reactivate)
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        // Managers and Admins share catalog management routes
                        .requestMatchers("/api/v1/manager/**").hasAnyRole("MANAGER", "ADMIN")
                        // All other write/stock routes require a valid ACCESS JWT + controller @PreAuthorize
                        .anyRequest().authenticated()
                )

                // Run stateless JWT verification BEFORE Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)

                .build();
    }
}
package com.orderpulse.product_service.config;

import com.orderpulse.product_service.security.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stateless, verify-only Spring Security configuration for {@code product-service}.
 *
 * <p>Implements zero-trust JWT authorization with:
 * <ul>
 *   <li>No {@code UserDetailsService}, {@code DaoAuthenticationProvider}, or {@code PasswordEncoder}
 *       (authentication and token minting belong solely to {@code user-service})</li>
 *   <li>Public storefront {@code GET} reads for active catalog items, Swagger UI, and Actuator probes</li>
 *   <li>3-tier RBAC matching {@code user-service}: {@code ROLE_USER}, {@code ROLE_MANAGER}, {@code ROLE_ADMIN}</li>
 *   <li>RFC 9457 {@code ProblemDetail} JSON responses for filter-chain {@code 401} and {@code 403} failures</li>
 * </ul>
 */
@Slf4j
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

    private final JwtAuthenticationFilter jwtAuthFilter;

    // Spring Boot 4 auto-configured Jackson 3 JsonMapper
    private final JsonMapper jsonMapper;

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

                // Emit RFC 9457 ProblemDetail JSON for failures that happen before DispatcherServlet
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemDetailAuthEntryPoint())
                        .accessDeniedHandler(problemDetailAccessDeniedHandler())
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

    /**
     * Prevents Spring Boot from also registering {@code @Component JwtAuthenticationFilter}
     * in the outer Servlet container chain outside Spring Security.
     */
    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> disableJwtFilterAutoRegistration(
            JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    // Returns 401 Unauthorized (with RFC 6750 WWW-Authenticate header) when JWT is missing/invalid/blacklisted
    private AuthenticationEntryPoint problemDetailAuthEntryPoint() {
        return (request, response, authException) -> {
            log.debug("Unauthorized request [method={}, path={}]: {}",
                    request.getMethod(), request.getRequestURI(), authException.getMessage());
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            writeProblemDetail(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "Unauthorized",
                    "Authentication is required to access this resource.",
                    "UNAUTHORIZED"
            );
        };
    }

    // Returns 403 Forbidden for URL-level role denials (method-level @PreAuthorize denials hit GlobalExceptionHandler)
    private AccessDeniedHandler problemDetailAccessDeniedHandler() {
        return (request, response, accessDeniedException) -> {
            log.warn("Access denied at filter chain [method={}, path={}]: {}",
                    request.getMethod(), request.getRequestURI(), accessDeniedException.getMessage());
            writeProblemDetail(
                    request,
                    response,
                    HttpStatus.FORBIDDEN,
                    "Forbidden",
                    "You do not have permission to perform this action.",
                    "ACCESS_DENIED"
            );
        };
    }

    // Serializes a flat RFC 9457 JSON body matching GlobalExceptionHandler field-for-field
    // (avoids depending on whether ProblemDetailJacksonMixin is registered on the standalone JsonMapper)
    private void writeProblemDetail(HttpServletRequest request,
                                    HttpServletResponse response,
                                    HttpStatus status,
                                    String title,
                                    String detail,
                                    String errorCode) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", title);
        body.put("status", status.value());
        body.put("detail", detail);
        body.put("instance", request.getRequestURI());
        body.put("errorCode", errorCode);
        body.put("timestamp", Instant.now().toString());

        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
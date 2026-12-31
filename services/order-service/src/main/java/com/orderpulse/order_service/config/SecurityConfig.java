package com.orderpulse.order_service.config;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
 * Stateless, verify-only Spring Security configuration for {@code order-service}.
 *
 * <p>Consumes {@code common-security}'s auto-configured {@link JwtAuthenticationFilter}
 * (single-pass HS256 + Redis logout-blacklist check populating {@code AuthenticatedUser}),
 * disabled servlet {@code FilterRegistrationBean}, and RFC 9457 {@code 401}/{@code 403}
 * {@code ProblemDetail} handlers.</p>
 *
 * <p>Unlike {@code product-service}, {@code order-service} exposes <b>no public business
 * endpoints</b> — every order API carries private customer data and requires a valid
 * {@code ACCESS} JWT plus service-level ownership or role checks. CORS is omitted here
 * because it is centralized at {@code api-gateway}.</p>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity // Enables @PreAuthorize / @PostAuthorize (prePostEnabled = true by default)
@RequiredArgsConstructor
public class SecurityConfig {

    // Infrastructure & OpenAPI documentation routes accessible without a JWT
    // (/actuator/metrics stays protected; matches user-service and product-service)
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

    // Auto-configured by CommonSecurityAutoConfiguration (single-pass filter + RFC 9457 handlers)
    private final JwtAuthenticationFilter jwtAuthFilter;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final AccessDeniedHandler accessDeniedHandler;

    /**
     * Defines the stateless HTTP security filter chain applied to every incoming request.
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
                        // Allow internal error dispatches so servlet errors aren't masked as 401
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        // hasRole("ADMIN") checks authority "ROLE_ADMIN" (platform-wide order admin routes)
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        // Managers and Admins share order fulfillment/management routes
                        .requestMatchers("/api/v1/manager/**").hasAnyRole("MANAGER", "ADMIN")
                        // All /api/v1/orders/** and remaining routes require a valid ACCESS JWT;
                        // fine-grained ownership (currentUser.isOwner(...)) is enforced in the service layer
                        .anyRequest().authenticated()
                )

                // Run stateless JWT verification BEFORE Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)

                .build();
    }
}
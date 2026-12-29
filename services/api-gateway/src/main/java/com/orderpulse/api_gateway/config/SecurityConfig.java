package com.orderpulse.api_gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

/**
 * Reactive Spring Security configuration for {@code api-gateway}.
 *
 * <p>Overrides Spring Boot's default HTTP Basic filter chain (auto-enabled by
 * {@code spring-boot-starter-security-oauth2-resource-server}) and keeps the
 * gateway stateless. Authorization, HS256 JWT verification, JTI blacklist checks,
 * and RFC 9457 {@code ProblemDetail} responses remain enforced by downstream
 * services ({@code user-service}, {@code product-service}, etc.).
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                // Stateless gateway: never create WebSessions
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchanges -> exchanges
                        .anyExchange().permitAll()
                )
                .build();
    }
}
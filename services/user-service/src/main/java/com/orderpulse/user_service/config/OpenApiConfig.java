package com.orderpulse.user_service.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * OpenAPI 3 / Swagger UI configuration for {@code user-service}.
 *
 * <p>Mirrors {@code product-service}'s configuration by registering the shared
 * {@value #BEARER_AUTH_SCHEME} JWT Bearer scheme for interactive testing at
 * {@code /swagger-ui/index.html}, defining API metadata and role-scoped tags,
 * and prioritizing a relative server URL so requests work both directly on port
 * {@code 9001} and behind {@code api-gateway}.
 */
@Configuration
public class OpenApiConfig {

    // Shared scheme name aligned with product-service and referenced by controller annotations
    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Value("${server.port:9001}")
    private String serverPort;

    @Bean
    public OpenAPI userServiceOpenApi() {
        SecurityScheme bearerScheme = new SecurityScheme()
                .name(BEARER_AUTH_SCHEME)
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Paste the raw HS256 ACCESS token from /api/v1/auth/login "
                        + "(do not paste a REFRESH token or include the 'Bearer ' prefix).");

        return new OpenAPI()
                .info(new Info()
                        .title("OrderPulse User Service API")
                        .version("1.0.0")
                        .description("""
                                Authentication, identity, and role-based access microservice for the
                                OrderPulse platform. Issues HS256 ACCESS and REFRESH JWTs with Redis-backed
                                logout revocation and enforces 3-tier RBAC (ROLE_USER, ROLE_MANAGER, ROLE_ADMIN).
                                Application errors follow RFC 9457 ProblemDetail (application/problem+json).
                                """)
                        .contact(new Contact().name("OrderPulse Platform")))
                // Relative URL first avoids CORS issues behind api-gateway;
                // localhost entry supports standalone local Swagger testing on port 9001
                .servers(List.of(
                        new Server()
                                .url("/")
                                .description("Current host (direct or via API Gateway)"),
                        new Server()
                                .url("http://localhost:" + serverPort)
                                .description("Local user-service")
                ))
                // Align these names with your existing controller @Tag(name = ...) values
                .tags(List.of(
                        new Tag()
                                .name("Authentication")
                                .description("Public registration, login, token refresh, and logout endpoints"),
                        new Tag()
                                .name("Users")
                                .description("Authenticated user profile and self-service account operations"),
                        new Tag()
                                .name("Manager")
                                .description("Management endpoints restricted to ROLE_MANAGER and ROLE_ADMIN"),
                        new Tag()
                                .name("Admin")
                                .description("Administrative user and role management restricted to ROLE_ADMIN")
                ))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH_SCHEME, bearerScheme))
                // Applied globally so Authorize attaches the JWT to protected calls.
                // Mark public /api/v1/auth/** methods (register, login, refresh) with @SecurityRequirements().
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME));
    }
}
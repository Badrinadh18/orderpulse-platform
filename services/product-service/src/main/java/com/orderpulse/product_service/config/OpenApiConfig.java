package com.orderpulse.product_service.config;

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
 * OpenAPI 3 / Swagger UI configuration for {@code product-service}.
 *
 * <p>Registers the JWT Bearer authentication scheme ({@value #BEARER_AUTH_SCHEME}) so
 * protected endpoints can be tested interactively from {@code /swagger-ui/index.html},
 * defines top-level API metadata and tags, and uses a relative server URL so requests
 * work both directly on port {@code 9002} and behind {@code api-gateway}.
 */
@Configuration
public class OpenApiConfig {

    // Shared scheme name referenced by @SecurityRequirement on protected controller methods
    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Value("${server.port:9002}")
    private String serverPort;

    @Bean
    public OpenAPI productServiceOpenApi() {
        SecurityScheme bearerScheme = new SecurityScheme()
                .name(BEARER_AUTH_SCHEME)
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Paste the raw HS256 ACCESS token from user-service (without the 'Bearer ' prefix).");

        return new OpenAPI()
                .info(new Info()
                        .title("OrderPulse Product Service API")
                        .version("1.0.0")
                        .description("""
                                Catalog, category, and inventory microservice for the OrderPulse platform.
                                Public GET endpoints return active catalog records only; management, admin,
                                and stock mutation routes require a valid ACCESS JWT with the appropriate role.
                                Errors follow RFC 9457 ProblemDetail (application/problem+json).
                                """)
                        .contact(new Contact().name("OrderPulse Platform")))
                // Relative URL first avoids CORS issues when accessed via api-gateway;
                // explicit localhost entry supports standalone local Swagger testing
                .servers(List.of(
                        new Server()
                                .url("/")
                                .description("Current host (direct or via API Gateway)"),
                        new Server()
                                .url("http://localhost:" + serverPort)
                                .description("Local product-service")
                ))
                // Top-level tags matching upcoming controllers in Step 10
                .tags(List.of(
                        new Tag()
                                .name("Categories")
                                .description("Storefront and admin category management"),
                        new Tag()
                                .name("Products")
                                .description("Storefront search, product lookup, admin CRUD, and atomic stock updates")
                ))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH_SCHEME, bearerScheme))
                // Applied globally so Swagger UI's Authorize button attaches the JWT on protected calls.
                // Public GET controller methods should add @SecurityRequirements() to display as unlocked.
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME));
    }
}
package com.orderpulse.order_service.config;

import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.order_service.exception.InsufficientStockException;
import com.orderpulse.order_service.exception.ProductServiceUnavailableException;
import feign.Logger;
import feign.RequestInterceptor;
import feign.Response;
import feign.Retryer;
import feign.codec.ErrorDecoder;
import io.jsonwebtoken.JwtException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Global OpenFeign configuration for {@code order-service}.
 *
 * <p><b>Component-Scan Note:</b> Because this class carries {@code @Configuration} inside
 * {@code order-service}'s component-scan tree, Spring Cloud OpenFeign automatically
 * applies these beans to <b>all</b> {@code @FeignClient} interfaces. Do <b>not</b> also
 * list {@code configuration = FeignConfig.class} on individual {@code @FeignClient}
 * annotations, or Spring will register duplicate beans inside the child client context.</p>
 *
 * <p>Provides four cross-cutting safeguards:</p>
 * <ol>
 *   <li><b>Bearer JWT forwarding</b> from the incoming servlet request (since
 *       {@code common-security} intentionally clears {@code Authentication.getCredentials()}).</li>
 *   <li><b>Retry disabled at Feign level</b> so non-idempotent stock reservations are never
 *       silently replayed and retries don't multiply with Resilience4j.</li>
 *   <li><b>Safe {@code BASIC} logging</b> so {@code Authorization} headers are never logged.</li>
 *   <li><b>RFC 9457 {@link ErrorDecoder}</b> translating {@code product-service} error
 *       responses back into {@code order-service} domain exceptions using Jackson 3.</li>
 * </ol>
 */
@Slf4j
@Configuration
public class FeignConfig {

    private static final String BEARER_PREFIX = "Bearer ";

    /** Caps error-body reads so an oversized proxy/HTML 5xx page cannot pressure heap memory. */
    private static final int MAX_ERROR_BODY_BYTES = 16 * 1024;

    /** Caps logged downstream error bodies to keep structured logs readable. */
    private static final int MAX_LOG_BODY_LENGTH = 500;

    /**
     * Forwards the caller's {@code Authorization: Bearer <jwt>} header to downstream services
     * so {@code product-service} can authenticate and authorize the request under the same
     * user identity.
     *
     * <p>Reads from {@link RequestContextHolder} rather than {@code SecurityContextHolder}
     * because {@code common-security}'s {@code JwtAuthenticationFilter} wipes credentials to
     * {@code null} after validating the token. Gracefully skips forwarding on non-HTTP
     * threads (e.g., Kafka consumers, schedulers, or {@code @Async} tasks).</p>
     */
    @Bean
    public RequestInterceptor bearerTokenForwardingInterceptor() {
        return template -> {
            // Respect an explicit Authorization header already set on the Feign method signature
            boolean alreadyHasAuth = template.headers().keySet().stream()
                    .anyMatch(HttpHeaders.AUTHORIZATION::equalsIgnoreCase);
            if (alreadyHasAuth) {
                return;
            }

            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
                log.debug("No active ServletRequestAttributes — skipping Authorization header forwarding for {}",
                        template.url());
                return;
            }

            String authHeader = attrs.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader == null
                    || authHeader.length() <= BEARER_PREFIX.length()
                    || !authHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
                return;
            }

            String token = authHeader.substring(BEARER_PREFIX.length()).trim();
            if (!token.isEmpty()) {
                template.header(HttpHeaders.AUTHORIZATION, BEARER_PREFIX + token);
            }
        };
    }

    /**
     * Disables OpenFeign's built-in retry loop.
     *
     * <p>Mutating calls like stock reservation must not be retried blindly at the HTTP
     * layer, and disabling Feign retries avoids stacking retries on top of Resilience4j
     * circuit-breaker / retry policies.</p>
     */
    @Bean
    public Retryer feignRetryer() {
        return Retryer.NEVER_RETRY;
    }

    /**
     * Uses {@code BASIC} logging (method, URL, status code, and execution time only).
     * Never switch this to {@code HEADERS} or {@code FULL} in shared/prod environments,
     * as those levels log raw {@code Authorization: Bearer <jwt>} credentials.
     *
     * <p>Only emits logs when the Feign client interface logger is set to {@code DEBUG}.</p>
     */
    @Bean
    public Logger.Level feignLoggerLevel() {
        return Logger.Level.BASIC;
    }

    /**
     * Registers the RFC 9457 {@link ProblemDetailErrorDecoder} reusing Spring Boot 4's
     * auto-configured Jackson 3 {@link ObjectMapper} (backed by {@code @Primary JsonMapper}).
     */
    @Bean
    public ErrorDecoder feignErrorDecoder(ObjectMapper objectMapper) {
        return new ProblemDetailErrorDecoder(objectMapper);
    }

    /**
     * Translates non-2xx responses from {@code product-service} into typed
     * {@code order-service} exceptions so {@code GlobalExceptionHandler} returns accurate
     * HTTP statuses without coupling Maven modules.
     *
     * <ul>
     *   <li>{@code 400} / unhandled {@code 4xx} &rarr; {@link IllegalArgumentException}</li>
     *   <li>{@code 401} &rarr; {@link JwtException} (safe message; no internal detail leaked)</li>
     *   <li>{@code 403} &rarr; {@link AccessDeniedException}</li>
     *   <li>{@code 404} &rarr; {@link ResourceNotFoundException}</li>
     *   <li>{@code 409} with {@code errorCode=INSUFFICIENT_STOCK} &rarr;
     *       {@link InsufficientStockException} (falls back to {@link IllegalStateException}
     *       if structured fields are missing/malformed)</li>
     *   <li>Other {@code 409} &rarr; {@link IllegalStateException}</li>
     *   <li>{@code 429} / {@code 5xx} &rarr; {@link ProductServiceUnavailableException}
     *       (triggers {@code 503} + {@code Retry-After: 15}; raw body logged server-side only)</li>
     * </ul>
     */
    static final class ProblemDetailErrorDecoder implements ErrorDecoder {

        private static final String INSUFFICIENT_STOCK_CODE = InsufficientStockException.ERROR_CODE;

        private final ObjectMapper objectMapper;

        ProblemDetailErrorDecoder(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        @Override
        public Exception decode(String methodKey, Response response) {
            int status = response.status();
            String operation = extractOperation(methodKey);
            String rawBody = readBodySafely(response);
            ParsedProblem problem = parseProblemDetail(rawBody);

            if (status >= 500 || status == 429) {
                log.error("Downstream product-service failure [operation={}, status={}, body={}]",
                        operation, status, truncateForLog(rawBody));
                // Pass null detailMessage so ProductServiceUnavailableException emits its safe
                // default message and never leaks raw stack traces, SQL, or HTML proxy errors.
                return new ProductServiceUnavailableException(operation, null);
            }

            log.warn("Downstream product-service rejected request [operation={}, status={}, errorCode={}]",
                    operation, status, problem.errorCode().isEmpty() ? "NONE" : problem.errorCode());

            return switch (status) {
                case 400 -> new IllegalArgumentException(
                        detailOrDefault(problem, "Invalid request sent to product-service."));
                case 401 -> new JwtException("Downstream authentication failed while calling product-service.");
                case 403 -> new AccessDeniedException(
                        detailOrDefault(problem, "You do not have permission to perform this action."));
                case 404 -> new ResourceNotFoundException(
                        detailOrDefault(problem, "Requested resource was not found in product-service."));
                case 409 -> mapConflict(problem);
                default -> new IllegalArgumentException(
                        detailOrDefault(problem, "Request rejected by product-service (HTTP " + status + ")."));
            };
        }

        /**
         * Maps {@code 409 Conflict} payloads: rebuilds {@link InsufficientStockException}
         * when {@code errorCode == "INSUFFICIENT_STOCK"} and all four fields validate cleanly;
         * otherwise returns {@link IllegalStateException} so HTTP {@code 409} is preserved
         * instead of turning a malformed downstream body into a {@code 500}.
         */
        private Exception mapConflict(ParsedProblem problem) {
            String fallbackDetail = detailOrDefault(problem, "Request conflicted with current product state.");
            if (!INSUFFICIENT_STOCK_CODE.equals(problem.errorCode()) || problem.root() == null) {
                return new IllegalStateException(fallbackDetail);
            }

            try {
                JsonNode root = problem.root();
                String rawProductId = root.path("productId").asString("");
                String skuCode = root.path("skuCode").asString("");
                JsonNode requestedNode = root.path("requestedQuantity");
                JsonNode availableNode = root.path("availableQuantity");

                if (rawProductId.isBlank()
                        || skuCode.isBlank()
                        || !requestedNode.isIntegralNumber()
                        || !availableNode.isIntegralNumber()) {
                    log.warn("INSUFFICIENT_STOCK response missing required fields — falling back to 409 IllegalStateException");
                    return new IllegalStateException(fallbackDetail);
                }

                UUID productId = UUID.fromString(rawProductId.trim());
                int requestedQty = requestedNode.asInt(-1);
                int availableQty = availableNode.asInt(-1);
                if (requestedQty <= 0 || availableQty < 0) {
                    log.warn("INSUFFICIENT_STOCK response has out-of-range quantities (req={}, avail={})",
                            requestedQty, availableQty);
                    return new IllegalStateException(fallbackDetail);
                }

                return new InsufficientStockException(productId, skuCode, requestedQty, availableQty);
            } catch (IllegalArgumentException ex) {
                log.warn("Failed to parse INSUFFICIENT_STOCK fields — falling back to 409 IllegalStateException: {}",
                        ex.getMessage());
                return new IllegalStateException(fallbackDetail);
            }
        }

        /** Parses an RFC 9457 JSON body using Jackson 3 (unchecked {@link JacksonException}). */
        private ParsedProblem parseProblemDetail(String rawBody) {
            if (rawBody.isBlank()) {
                return ParsedProblem.EMPTY;
            }
            try {
                JsonNode root = objectMapper.readTree(rawBody);
                if (root == null || !root.isObject()) {
                    return ParsedProblem.EMPTY;
                }
                return new ParsedProblem(
                        root.path("errorCode").asString(""),
                        root.path("detail").asString(""),
                        root
                );
            } catch (JacksonException ex) {
                // Non-JSON response (e.g., plain text or HTML from a proxy/load balancer)
                log.debug("Downstream error body is not valid JSON: {}", ex.getMessage());
                return ParsedProblem.EMPTY;
            }
        }

        /** Reads at most {@link #MAX_ERROR_BODY_BYTES} bytes and closes the stream cleanly. */
        private String readBodySafely(Response response) {
            if (response.body() == null) {
                return "";
            }
            try (InputStream in = response.body().asInputStream()) {
                byte[] bytes = in.readNBytes(MAX_ERROR_BODY_BYTES);
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                log.warn("Unable to read Feign error response body: {}", ex.getMessage());
                return "";
            }
        }

        /** Extracts {@code reserveStock} from {@code ProductClient#reserveStock(UUID,...)}. */
        private String extractOperation(String methodKey) {
            if (methodKey == null || methodKey.isBlank()) {
                return "product-service-call";
            }
            int hashIdx = methodKey.indexOf('#');
            String afterHash = (hashIdx >= 0 && hashIdx < methodKey.length() - 1)
                    ? methodKey.substring(hashIdx + 1)
                    : methodKey;
            int parenIdx = afterHash.indexOf('(');
            String op = (parenIdx > 0 ? afterHash.substring(0, parenIdx) : afterHash).trim();
            return op.isEmpty() ? "product-service-call" : op;
        }

        private String detailOrDefault(ParsedProblem problem, String fallback) {
            return problem.detail().isBlank() ? fallback : problem.detail();
        }

        /** Strips CR/LF (log-injection guard) and caps logged error payload length. */
        private String truncateForLog(String value) {
            if (value == null || value.isBlank()) {
                return "<empty>";
            }
            String sanitized = value.replace('\r', ' ').replace('\n', ' ');
            return sanitized.length() > MAX_LOG_BODY_LENGTH
                    ? sanitized.substring(0, MAX_LOG_BODY_LENGTH) + "..."
                    : sanitized;
        }

        private record ParsedProblem(String errorCode, String detail, JsonNode root) {
            static final ParsedProblem EMPTY = new ParsedProblem("", "", null);
        }
    }
}
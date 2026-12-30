package com.orderpulse.common.security.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;

/**
 * Shared RFC 9457 {@link ProblemDetail} {@link AccessDeniedHandler} for servlet-based
 * OrderPulse microservices.
 *
 * <p>Intercepts {@link AccessDeniedException} (and Spring Security 7's
 * {@code AuthorizationDeniedException} subclass) raised inside the security filter chain
 * — for example, {@code ROLE_USER} calling a {@code /api/v1/admin/**} route — and emits
 * the exact same {@code 403 Forbidden} {@code application/problem+json} payload produced
 * by {@code GlobalExceptionHandler.handleAccessDenied(...)} for {@code @PreAuthorize}
 * method-level denials.</p>
 *
 * <p><b>Registration Note:</b> Intentionally omits {@code @Component}. Wired via
 * {@code CommonSecurityAutoConfiguration} using Spring Boot 4's auto-configured
 * Jackson 3 {@link ObjectMapper} bean (backed by {@code JsonMapper} with
 * {@code ProblemDetailJacksonMixin} registered so custom properties serialize at the
 * top level).</p>
 */
@Slf4j
public class ProblemDetailAccessDeniedHandler implements AccessDeniedHandler {

    private static final String ERROR_CODE_ACCESS_DENIED = "ACCESS_DENIED";
    private static final String TITLE_FORBIDDEN = "Forbidden";
    private static final String DETAIL_FORBIDDEN =
            "You do not have permission to perform this action.";

    private final ObjectMapper objectMapper;

    public ProblemDetailAccessDeniedHandler(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public void handle(@NonNull HttpServletRequest request,
                       @NonNull HttpServletResponse response,
                       @NonNull AccessDeniedException accessDeniedException)
            throws IOException {

        if (response.isCommitted()) {
            log.debug("Response already committed; skipping 403 ProblemDetail write [path={}]",
                    request.getRequestURI());
            return;
        }

        // Logged at WARN (unlike routine 401 probes) because an authenticated caller
        // hitting a restricted endpoint is a security/RBAC event worth monitoring.
        // Exception details stay strictly server-side so required role names never leak.
        log.warn("Access denied [method={}, path={}]: {}",
                request.getMethod(), request.getRequestURI(), accessDeniedException.getMessage());

        ProblemDetail problem = buildProblem(request.getRequestURI());
        byte[] jsonBody = objectMapper.writeValueAsBytes(problem);

        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentLength(jsonBody.length);
        response.getOutputStream().write(jsonBody);
    }

    /**
     * Builds a standardized {@code 403} RFC 9457 {@link ProblemDetail} matching
     * {@code ProblemDetailAuthenticationEntryPoint} and {@code GlobalExceptionHandler}.
     */
    private static ProblemDetail buildProblem(String requestUri) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, DETAIL_FORBIDDEN);
        problem.setTitle(TITLE_FORBIDDEN);
        setSafeInstance(problem, requestUri);
        problem.setProperty("errorCode", ERROR_CODE_ACCESS_DENIED);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Explicitly populates {@code instance} from {@code requestUri} (skipping malformed
     * paths that fail {@link URI#create(String)}) so behavior stays consistent across
     * Spring Framework 7.x versions.
     */
    private static void setSafeInstance(ProblemDetail problem, String requestUri) {
        if (requestUri == null || requestUri.isBlank()) {
            return;
        }
        try {
            problem.setInstance(URI.create(requestUri));
        } catch (IllegalArgumentException ignored) {
            log.debug("Skipping non-URI path for ProblemDetail instance: {}", requestUri);
        }
    }
}

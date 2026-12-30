package com.orderpulse.common.security.exception;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;

/**
 * Shared RFC 9457 {@link ProblemDetail} {@link AuthenticationEntryPoint} for servlet-based
 * OrderPulse microservices.
 *
 * <p>Intercepts unauthenticated requests inside the Spring Security filter chain (before
 * {@code DispatcherServlet} invokes {@code GlobalExceptionHandler}) and emits a consistent
 * {@code 401 Unauthorized} {@code application/problem+json} response matching the exact
 * {@code status}, {@code title}, {@code detail}, {@code instance}, {@code errorCode},
 * and {@code timestamp} schema used by {@code GlobalExceptionHandler}.</p>
 *
 * <p><b>Token Failure Distinction:</b> Reads the generic marker attribute set by
 * {@link JwtAuthenticationFilter#AUTH_FAILURE_REASON_ATTR} to differentiate a missing
 * token ({@code UNAUTHORIZED}) from a blank, invalid, expired, or revoked Bearer token
 * ({@code INVALID_TOKEN}) without leaking raw JWT values or parser diagnostics.</p>
 *
 * <p><b>Registration Note:</b> Intentionally omits {@code @Component}. Wired via
 * {@code CommonSecurityAutoConfiguration} using Spring Boot 4's auto-configured
 * Jackson 3 {@link ObjectMapper} bean (which includes {@code ProblemDetail} mix-in
 * support so custom properties flatten cleanly to top-level JSON fields).</p>
 */
@Slf4j
public class ProblemDetailAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private static final String ERROR_CODE_UNAUTHORIZED  = "UNAUTHORIZED";
    private static final String ERROR_CODE_INVALID_TOKEN = JwtAuthenticationFilter.FAILURE_INVALID_TOKEN;

    private static final String TITLE_UNAUTHORIZED  = "Unauthorized";
    private static final String TITLE_INVALID_TOKEN = "Invalid Token";

    private static final String DETAIL_UNAUTHORIZED =
            "Authentication is required to access this resource.";
    private static final String DETAIL_INVALID_TOKEN =
            "The provided access token is invalid, expired, or revoked.";

    // RFC 6750 Section 3 Bearer challenge headers (standard OAuth/JWT 401 contract)
    private static final String WWW_AUTH_MISSING_TOKEN =
            "Bearer realm=\"orderpulse\"";
    private static final String WWW_AUTH_INVALID_TOKEN =
            "Bearer realm=\"orderpulse\", error=\"invalid_token\", "
                    + "error_description=\"The access token is invalid, expired, or revoked.\"";

    private final ObjectMapper objectMapper;

    public ProblemDetailAuthenticationEntryPoint(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public void commence(@NonNull HttpServletRequest request,
                         @NonNull HttpServletResponse response,
                         @NonNull AuthenticationException authException)
            throws IOException {

        if (response.isCommitted()) {
            log.debug("Response already committed; skipping 401 ProblemDetail write [path={}]",
                    request.getRequestURI());
            return;
        }

        boolean invalidToken = ERROR_CODE_INVALID_TOKEN.equals(
                request.getAttribute(JwtAuthenticationFilter.AUTH_FAILURE_REASON_ATTR));

        String title     = invalidToken ? TITLE_INVALID_TOKEN : TITLE_UNAUTHORIZED;
        String detail    = invalidToken ? DETAIL_INVALID_TOKEN : DETAIL_UNAUTHORIZED;
        String errorCode = invalidToken ? ERROR_CODE_INVALID_TOKEN : ERROR_CODE_UNAUTHORIZED;
        String challenge = invalidToken ? WWW_AUTH_INVALID_TOKEN : WWW_AUTH_MISSING_TOKEN;

        // Keep raw AuthenticationException details strictly server-side
        log.debug("Authentication required [method={}, path={}, errorCode={}]: {}",
                request.getMethod(), request.getRequestURI(), errorCode, authException.getMessage());

        ProblemDetail problem = buildProblem(title, detail, errorCode, request.getRequestURI());
        byte[] jsonBody = objectMapper.writeValueAsBytes(problem);

        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentLength(jsonBody.length);
        response.getOutputStream().write(jsonBody);
    }

    /**
     * Builds a standardized {@code 401} RFC 9457 {@link ProblemDetail} matching
     * {@code GlobalExceptionHandler}'s exact field contract.
     */
    private static ProblemDetail buildProblem(String title,
                                              String detail,
                                              String errorCode,
                                              String requestUri) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, detail);
        problem.setTitle(title);
        setSafeInstance(problem, requestUri);
        problem.setProperty("errorCode", errorCode);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Skips {@code instance} if a malformed request path would fail {@link URI#create(String)},
     * matching {@code GlobalExceptionHandler.setSafeInstance(...)}.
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

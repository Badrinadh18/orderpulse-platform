package com.orderpulse.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/**
 * Stateless servlet filter executed once per HTTP request to authenticate callers
 * via {@code Authorization: Bearer <ACCESS_JWT>}.
 *
 * <p><b>Processing Flow:</b></p>
 * <ol>
 *   <li>Skips work if the request already carries a real authenticated principal
 *       (supports {@code @WithMockUser} tests and upstream pre-authentication while
 *       still allowing an {@link AnonymousAuthenticationToken} to be replaced).</li>
 *   <li>Parses the {@code Bearer} scheme case-insensitively (RFC 9110 Section 11.1);
 *       if absent or non-Bearer, passes through unauthenticated so public endpoints
 *       succeed and protected endpoints are rejected with {@code 401}.</li>
 *   <li>Delegates signature, algorithm, expiration, {@code type=ACCESS}, {@code sub},
 *       {@code jti}, {@code userId}, and blacklist validation to {@link JwtTokenService}
 *       in a single cryptographic pass.</li>
 *   <li>Stores the immutable {@link AuthenticatedUser} principal and normalized
 *       authorities in a fresh {@link SecurityContext} (Spring Security 7 thread
 *       isolation) with zero calls to {@code user_db}.</li>
 * </ol>
 *
 * <p><b>Registration Note:</b> Intentionally omits {@code @Component}. Wired by
 * {@code CommonSecurityAutoConfiguration} (with a disabled {@code FilterRegistrationBean}
 * so the servlet container never runs this filter a second time outside the Spring
 * Security filter chain). Default {@code OncePerRequestFilter} behavior skips error
 * and async re-dispatches automatically.</p>
 *
 * <p><b>Fail-Closed Behavior:</b> Invalid/expired/revoked tokens return
 * {@link Optional#empty()} and leave the context unauthenticated. If Redis fails
 * while {@code jwt.fail-open-on-redis-error=false}, that runtime exception is
 * intentionally allowed to propagate rather than masquerading as a {@code 401}.</p>
 */
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /**
     * Request attribute storing a safe, generic failure tag (never raw JWTs or parser
     * details) so {@code ProblemDetailAuthenticationEntryPoint} can distinguish a
     * rejected Bearer token ({@code INVALID_TOKEN}) from a missing one.
     */
    public static final String AUTH_FAILURE_REASON_ATTR =
            JwtAuthenticationFilter.class.getName() + ".AUTH_FAILURE_REASON";

    /** Safe error-code tag recorded when a supplied Bearer token is blank or rejected. */
    public static final String FAILURE_INVALID_TOKEN = "INVALID_TOKEN";

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
    private final WebAuthenticationDetailsSource detailsSource = new WebAuthenticationDetailsSource();

    public JwtAuthenticationFilter(JwtTokenService jwtTokenService) {
        this.jwtTokenService = Objects.requireNonNull(jwtTokenService, "jwtTokenService must not be null");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        // 1. Preserve existing non-anonymous authentication (e.g., @WithMockUser tests)
        Authentication existingAuth = SecurityContextHolder.getContext().getAuthentication();
        if (existingAuth != null
                && existingAuth.isAuthenticated()
                && !(existingAuth instanceof AnonymousAuthenticationToken)) {
            filterChain.doFilter(request, response);
            return;
        }

        // 2. Skip if no Bearer Authorization header is present
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (!startsWithBearerScheme(authHeader)) {
            filterChain.doFilter(request, response);
            return;
        }

        // Reject blank "Bearer   " tokens cleanly without invoking crypto parsing
        String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();
        if (!StringUtils.hasText(jwt)) {
            log.debug("Blank Bearer token on {} {}", request.getMethod(), request.getRequestURI());
            request.setAttribute(AUTH_FAILURE_REASON_ATTR, FAILURE_INVALID_TOKEN);
            filterChain.doFilter(request, response);
            return;
        }

        // 3. Single-pass cryptographic + type=ACCESS + claim + blacklist validation
        Optional<AuthenticatedUser> authenticatedUserOpt = jwtTokenService.parseAndAuthenticateAccessToken(jwt);
        if (authenticatedUserOpt.isEmpty()) {
            log.debug("Unauthenticated request with rejected JWT for {} {}",
                    request.getMethod(), request.getRequestURI());
            request.setAttribute(AUTH_FAILURE_REASON_ATTR, FAILURE_INVALID_TOKEN);
            filterChain.doFilter(request, response);
            return;
        }

        // 4. Populate a fresh SecurityContext (zero credentials retained in memory)
        AuthenticatedUser principal = authenticatedUserOpt.get();
        UsernamePasswordAuthenticationToken authToken =
                UsernamePasswordAuthenticationToken.authenticated(
                        principal,
                        null,
                        principal.toAuthorities()
                );
        authToken.setDetails(detailsSource.buildDetails(request));

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authToken);
        SecurityContextHolder.setContext(context);

        log.debug("Authenticated user '{}' (userId={}, roles={}) for {} {}",
                principal.username(), principal.userId(), principal.roles(),
                request.getMethod(), request.getRequestURI());

        filterChain.doFilter(request, response);
    }

    /**
     * Checks for the {@code "Bearer "} scheme case-insensitively per RFC 9110 Section 11.1
     * without regex or string allocation overhead.
     */
    private static boolean startsWithBearerScheme(String headerValue) {
        return headerValue != null
                && headerValue.length() >= BEARER_PREFIX.length()
                && headerValue.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length());
    }
}
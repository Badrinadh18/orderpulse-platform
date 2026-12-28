package com.orderpulse.user_service.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet filter that executes once per HTTP request to authenticate users via JWT.
 *
 * <p>Processing flow:
 * <ol>
 *   <li>Reads the {@code Authorization: Bearer <token>} header.</li>
 *   <li>If missing or not a Bearer token, passes the request down the chain unauthenticated
 *       (public endpoints like /auth/** still succeed; protected ones are rejected by Spring Security).</li>
 *   <li>Extracts the username ('sub') and verifies the token is an {@code ACCESS} token
 *       (prevents long-lived {@code REFRESH} tokens from being used on regular APIs).</li>
 *   <li>Loads the user from {@code user_db}, verifies signature/expiry/blacklist/account status,
 *       and stores the authenticated principal in {@link SecurityContextHolder}.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTH_HEADER       = "Authorization";
    private static final String BEARER_PREFIX     = "Bearer ";
    private static final String ACCESS_TOKEN_TYPE = "ACCESS";

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        final String authHeader = request.getHeader(AUTH_HEADER);

        // No Bearer token present -> continue filter chain without setting authentication
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();
        final String username;
        final String tokenType;

        try {
            // Parse username and token type; throws JwtException if malformed, expired, or tampered
            username = jwtService.extractUsername(jwt);
            tokenType = jwtService.extractClaim(jwt, claims -> claims.get("type", String.class));
        } catch (Exception ex) {
            log.debug("Invalid JWT on {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
            filterChain.doFilter(request, response);
            return;
        }

        // Security guard: reject REFRESH tokens when calling normal protected endpoints
        if (!ACCESS_TOKEN_TYPE.equals(tokenType)) {
            log.debug("Rejected non-ACCESS token (type={}) on {}", tokenType, request.getRequestURI());
            filterChain.doFilter(request, response);
            return;
        }

        // Authenticate only if username was extracted and no authentication exists in this request context yet
        if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                UserDetails userDetails = userDetailsService.loadUserByUsername(username);

                // Validate signature, expiry, Redis logout blacklist, AND current account status
                boolean accountActive = userDetails.isEnabled() && userDetails.isAccountNonLocked();

                if (accountActive && jwtService.isTokenValid(jwt, userDetails)) {
                    UsernamePasswordAuthenticationToken authToken =
                            new UsernamePasswordAuthenticationToken(
                                    userDetails,
                                    null, // Never keep credentials/password in the SecurityContext
                                    userDetails.getAuthorities()
                            );
                    // Attach request metadata (remote IP, session info) for audit logging
                    authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                    SecurityContextHolder.getContext().setAuthentication(authToken);
                    log.debug("Authenticated user '{}' via JWT for {} {}",
                            username, request.getMethod(), request.getRequestURI());
                }
            } catch (UsernameNotFoundException ex) {
                // User was deleted after the token was issued -> leave context unauthenticated
                log.debug("User '{}' from valid JWT no longer exists in DB", username);
            }
        }

        filterChain.doFilter(request, response);
    }
}
package com.orderpulse.product_service.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Stateless servlet filter executed once per HTTP request to verify Bearer JWTs.
 *
 * <p>Processing flow:
 * <ol>
 *   <li>Skips work if the request already carries an authenticated {@link SecurityContext}.</li>
 *   <li>Reads the {@code Authorization: Bearer <token>} header; if absent, continues
 *       unauthenticated so public catalog reads succeed and protected writes return {@code 401}.</li>
 *   <li>Delegates signature, expiration, {@code type=ACCESS}, {@code sub}/{@code jti}, and
 *       Redis logout-blacklist verification to {@link JwtService} in a single pass.</li>
 *   <li>Stores the username and {@code ROLE_*} authorities in a fresh {@link SecurityContext}
 *       with zero database calls to {@code user_db}.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTH_HEADER   = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        // Skip parsing if already authenticated (e.g., @WithMockUser tests or upstream pre-auth)
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        final String authHeader = request.getHeader(AUTH_HEADER);

        // No Bearer header present -> continue unauthenticated
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();

        // Single pass: verifies HS256 signature, exp, type=ACCESS, sub/jti, and Redis blacklist
        Optional<Claims> verifiedClaims = jwtService.parseAndValidateAccessToken(jwt);
        if (verifiedClaims.isEmpty()) {
            log.debug("Unauthenticated request with rejected JWT for {} {}",
                    request.getMethod(), request.getRequestURI());
            filterChain.doFilter(request, response);
            return;
        }

        Claims claims = verifiedClaims.get();
        String username = claims.getSubject();
        List<SimpleGrantedAuthority> authorities = jwtService.extractAuthorities(claims);

        UsernamePasswordAuthenticationToken authToken =
                new UsernamePasswordAuthenticationToken(
                        username,
                        null,        // Never keep raw JWT or credentials in SecurityContext
                        authorities
                );
        // Attach request metadata (remote IP, etc.) for audit logging
        authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

        // Create a fresh SecurityContext (recommended in Spring Security 7 for thread isolation)
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authToken);
        SecurityContextHolder.setContext(context);

        log.debug("Authenticated user '{}' (roles={}) via JWT for {} {}",
                username, authorities, request.getMethod(), request.getRequestURI());

        filterChain.doFilter(request, response);
    }
}
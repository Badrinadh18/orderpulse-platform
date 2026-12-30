package com.orderpulse.user_service.security;

import com.orderpulse.common.security.JwtAuthenticationFilter;
import com.orderpulse.common.security.JwtTokenService;
import io.jsonwebtoken.Claims;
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
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.Optional;

/**
 * Overrides {@code common-security}'s stateless filter in {@code user-service} only
 * so live account status ({@code enabled}, {@code accountNonLocked}) is enforced
 * directly against {@code user_db} while reusing single-pass token verification.
 */
@Slf4j
public class UserJwtAuthenticationFilter extends JwtAuthenticationFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService tokenService;
    private final UserDetailsService userDetailsService;
    private final WebAuthenticationDetailsSource detailsSource = new WebAuthenticationDetailsSource();

    public UserJwtAuthenticationFilter(JwtTokenService tokenService,
                                       UserDetailsService userDetailsService) {
        super(tokenService);
        this.tokenService = tokenService;
        this.userDetailsService = userDetailsService;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        Authentication existingAuth = SecurityContextHolder.getContext().getAuthentication();
        if (existingAuth != null
                && existingAuth.isAuthenticated()
                && !(existingAuth instanceof AnonymousAuthenticationToken)) {
            filterChain.doFilter(request, response);
            return;
        }

        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null
                || authHeader.length() < BEARER_PREFIX.length()
                || !authHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            filterChain.doFilter(request, response);
            return;
        }

        String jwt = authHeader.substring(BEARER_PREFIX.length()).trim();
        Optional<Claims> verified = StringUtils.hasText(jwt)
                ? tokenService.parseAndValidateAccessToken(jwt)
                : Optional.empty();
        if (verified.isEmpty()) {
            request.setAttribute(AUTH_FAILURE_REASON_ATTR, FAILURE_INVALID_TOKEN);
            filterChain.doFilter(request, response);
            return;
        }

        String username = verified.get().getSubject();
        try {
            UserDetails userDetails = userDetailsService.loadUserByUsername(username);
            if (userDetails.isEnabled() && userDetails.isAccountNonLocked()) {
                UsernamePasswordAuthenticationToken authToken =
                        UsernamePasswordAuthenticationToken.authenticated(
                                userDetails, null, userDetails.getAuthorities());
                authToken.setDetails(detailsSource.buildDetails(request));

                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(authToken);
                SecurityContextHolder.setContext(context);
            } else {
                request.setAttribute(AUTH_FAILURE_REASON_ATTR, FAILURE_INVALID_TOKEN);
            }
        } catch (UsernameNotFoundException ex) {
            log.debug("User '{}' from valid JWT no longer exists in DB", username);
            request.setAttribute(AUTH_FAILURE_REASON_ATTR, FAILURE_INVALID_TOKEN);
        }

        filterChain.doFilter(request, response);
    }
}
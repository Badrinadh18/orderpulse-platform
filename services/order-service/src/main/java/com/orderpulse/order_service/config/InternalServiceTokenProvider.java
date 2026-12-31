package com.orderpulse.order_service.security;

import com.orderpulse.common.security.JwtProperties;
import com.orderpulse.common.security.JwtTokenService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * Mints short-lived internal {@code ACCESS} JWTs so {@code order-service} can call
 * privileged {@code product-service} stock endpoints ({@code PATCH .../stock/decrement}
 * requires {@code ROLE_ADMIN}; {@code .../stock/increment} requires {@code ROLE_MANAGER}
 * or {@code ROLE_ADMIN}) without forwarding a customer's {@code ROLE_USER} token or
 * weakening {@code ProductController}'s {@code @PreAuthorize} guards.
 *
 * <p>Reuses {@code common-security}'s auto-configured {@link JwtTokenService} directly
 * (no duplicate signing logic). {@code userId} and {@code email} claims are intentionally
 * omitted; {@code JwtTokenService.parseAndAuthenticateAccessToken} accepts both as
 * {@code null} for machine-to-machine tokens.</p>
 *
 * <p><b>Minting per call vs. caching:</b> HS256 signing takes microseconds and avoids
 * shared mutable state, near-expiry race conditions across network hops, and stale-token
 * revocation bugs.</p>
 */
@Slf4j
@Component
public class InternalServiceTokenProvider {

    public static final String SERVICE_SUBJECT = "order-service";
    public static final String SERVICE_ROLE = "ROLE_ADMIN";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final long RECOMMENDED_MAX_TTL_MS = 300_000L; // 5 minutes

    /** Immutable, thread-safe synthetic principal (password unused by JwtTokenService). */
    private static final UserDetails SERVICE_PRINCIPAL = new User(
            SERVICE_SUBJECT,
            "",
            List.of(new SimpleGrantedAuthority(SERVICE_ROLE))
    );

    private final JwtTokenService jwtTokenService;

    /**
     * Validates {@code jwt.access-token-expiry-ms} eagerly so missing configuration
     * fails startup immediately rather than on the first order request.
     */
    public InternalServiceTokenProvider(JwtTokenService jwtTokenService,
                                        JwtProperties jwtProperties) {
        this.jwtTokenService = Objects.requireNonNull(jwtTokenService, "jwtTokenService must not be null");
        long expiryMs = Objects.requireNonNull(jwtProperties, "jwtProperties must not be null")
                .requireAccessTokenExpiryMs();

        if (expiryMs > RECOMMENDED_MAX_TTL_MS) {
            log.warn("Internal service JWT TTL ({} ms) exceeds recommended limit ({} ms); consider setting 60000 ms",
                    expiryMs, RECOMMENDED_MAX_TTL_MS);
        }
        log.info("Initialized InternalServiceTokenProvider [subject={}, role={}, ttlMs={}]",
                SERVICE_SUBJECT, SERVICE_ROLE, expiryMs);
    }

    /**
     * Returns a ready-to-send {@code "Bearer <jwt>"} header value for
     * {@code ProductClient.decrementStock(...)} and {@code incrementStock(...)}.
     */
    public String getBearerAuthorizationHeader() {
        return BEARER_PREFIX + generateAccessToken();
    }

    /**
     * Generates a fresh, short-lived HS256 {@code ACCESS} JWT signed with the shared
     * {@code jwt.secret} and carrying a unique {@code jti}.
     */
    public String generateAccessToken() {
        return jwtTokenService.generateAccessToken(SERVICE_PRINCIPAL);
    }
}
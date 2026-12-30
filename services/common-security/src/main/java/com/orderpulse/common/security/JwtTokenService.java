package com.orderpulse.common.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Shared, thread-safe JWT issuance, single-pass verification, and logout-blacklisting
 * service for all OrderPulse microservices.
 *
 * <p><b>Fixes Consolidated from {@code user-service} &amp; {@code product-service}:</b></p>
 * <ul>
 *   <li><b>Single cryptographic pass:</b> Parses and verifies signature, algorithm
 *       ({@code HS256}), expiration, {@code type}, {@code sub}, {@code jti}, and Redis
 *       blacklist once per request instead of up to 5× per request.</li>
 *   <li><b>Sub-second logout TTL fix:</b> {@link #blacklistToken(String)} parses once
 *       and stores remaining lifetime with {@link Duration#ofMillis(long)} instead of
 *       truncating via integer-second division.</li>
 *   <li><b>Reserved-claim protection:</b> {@link #buildToken} applies caller-supplied
 *       {@code extraClaims} before setting {@code type} and {@code roles}, preventing
 *       accidental or malicious claim spoofing.</li>
 *   <li><b>Optional Redis decoupling:</b> Delegates revocation lookups/writes to
 *       {@link TokenBlacklist} so this class never imports {@code StringRedisTemplate}
 *       directly (safe for non-Redis services and fast unit tests).</li>
 * </ul>
 *
 * <p>Intentionally omits {@code @Service}: registered via {@code CommonSecurityAutoConfiguration}
 * with {@code @ConditionalOnMissingBean}.</p>
 */
@Slf4j
public class JwtTokenService {

    // ── Shared JWT Claim Contract (synced with UserServiceImpl) ───────────────

    public static final String CLAIM_TYPE    = "type";
    public static final String CLAIM_ROLES   = "roles";
    public static final String CLAIM_USER_ID = "userId";
    public static final String CLAIM_EMAIL   = "email";

    public static final String TOKEN_TYPE_ACCESS  = "ACCESS";
    public static final String TOKEN_TYPE_REFRESH = "REFRESH";

    private static final String EXPECTED_ALGORITHM = Jwts.SIG.HS256.getId();

    private final JwtProperties properties;
    private final TokenBlacklist tokenBlacklist;
    private final Clock clock;

    // Pre-computed once at startup; both SecretKey and JwtParser are immutable and thread-safe
    private final SecretKey signingKey;
    private final JwtParser jwtParser;

    /**
     * Convenience constructor for non-Redis contexts or unit tests (no-op blacklist, UTC clock).
     */
    public JwtTokenService(JwtProperties properties) {
        this(properties, TokenBlacklist.NOOP, Clock.systemUTC());
    }

    /**
     * Production constructor wired by {@code CommonSecurityAutoConfiguration} with a
     * Redis-backed {@link TokenBlacklist} when Redis is present.
     */
    public JwtTokenService(JwtProperties properties, TokenBlacklist tokenBlacklist) {
        this(properties, tokenBlacklist, Clock.systemUTC());
    }

    /**
     * Canonical constructor allowing deterministic {@link Clock} injection in unit tests
     * without {@code Thread.sleep(...)}.
     */
    public JwtTokenService(JwtProperties properties,
                           TokenBlacklist tokenBlacklist,
                           Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.tokenBlacklist = Objects.requireNonNull(tokenBlacklist, "tokenBlacklist must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");

        // Uses raw UTF-8 bytes (not Base64) to match user-service & product-service byte-for-byte
        this.signingKey = Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
        this.jwtParser = Jwts.parser()
                .verifyWith(this.signingKey)
                .clock(() -> Date.from(this.clock.instant()))
                .clockSkewSeconds(properties.clockSkewSeconds())
                .build();
    }

    // ── Token Issuance (used by user-service) ─────────────────────────────────

    /**
     * Generates a short-lived {@code ACCESS} token with no extra custom claims.
     */
    public String generateAccessToken(UserDetails userDetails) {
        return generateAccessToken(Map.of(), userDetails);
    }

    /**
     * Type-safe convenience method matching {@code UserServiceImpl}'s exact claim contract
     * ({@code userId} and {@code email}) without scattering raw claim-key strings.
     */
    public String generateAccessToken(UUID userId, String email, UserDetails userDetails) {
        Map<String, Object> extraClaims = new LinkedHashMap<>();
        if (userId != null) {
            extraClaims.put(CLAIM_USER_ID, userId.toString());
        }
        if (StringUtils.hasText(email)) {
            extraClaims.put(CLAIM_EMAIL, email.trim());
        }
        return generateAccessToken(extraClaims, userDetails);
    }

    /**
     * Generates a short-lived {@code ACCESS} token carrying optional extra claims.
     * Fails fast if {@code jwt.access-token-expiry-ms} is not configured.
     */
    public String generateAccessToken(Map<String, Object> extraClaims, UserDetails userDetails) {
        return buildToken(
                extraClaims,
                userDetails,
                properties.requireAccessTokenExpiryMs(),
                TOKEN_TYPE_ACCESS
        );
    }

    /**
     * Generates a long-lived {@code REFRESH} token used solely to mint new {@code ACCESS} tokens.
     * Fails fast if {@code jwt.refresh-token-expiry-ms} is not configured.
     */
    public String generateRefreshToken(UserDetails userDetails) {
        return buildToken(
                Map.of(),
                userDetails,
                properties.requireRefreshTokenExpiryMs(),
                TOKEN_TYPE_REFRESH
        );
    }

    private String buildToken(Map<String, Object> extraClaims,
                              UserDetails userDetails,
                              long expiryMs,
                              String tokenType) {
        Objects.requireNonNull(userDetails, "userDetails must not be null");
        String username = userDetails.getUsername();
        if (!StringUtils.hasText(username)) {
            throw new IllegalArgumentException("userDetails.getUsername() must not be blank");
        }

        List<String> roles = extractNormalizedAuthorities(userDetails);

        // Apply caller-supplied claims FIRST so reserved claims (type, roles) can never be overwritten
        Map<String, Object> claims = new LinkedHashMap<>();
        if (extraClaims != null && !extraClaims.isEmpty()) {
            claims.putAll(extraClaims);
        }
        claims.put(CLAIM_TYPE, tokenType);
        claims.put(CLAIM_ROLES, roles);

        Instant now = clock.instant();
        Instant expiry = now.plusMillis(expiryMs);

        return Jwts.builder()
                .claims(claims)
                .subject(username.trim())             // 'sub': unique username
                .id(UUID.randomUUID().toString())     // 'jti': unique ID for Redis logout blacklist
                .issuedAt(Date.from(now))             // 'iat': issuance instant
                .expiration(Date.from(expiry))        // 'exp': expiration instant
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    // ── Single-Pass Verification ──────────────────────────────────────────────

    /**
     * Verifies an incoming Bearer {@code ACCESS} token in a single cryptographic pass
     * and maps its claims into an immutable {@link AuthenticatedUser} principal.
     *
     * <p>Rejects (returns {@link Optional#empty()} for) blank tokens, non-HS256 algorithms,
     * invalid signatures, expired tokens, non-{@code ACCESS} tokens (e.g., {@code REFRESH}),
     * missing {@code sub}/{@code jti}, malformed {@code userId} UUIDs, and blacklisted JTIs.</p>
     */
    public Optional<AuthenticatedUser> parseAndAuthenticateAccessToken(String token) {
        Optional<Claims> verified = parseAndValidateToken(token, TOKEN_TYPE_ACCESS);
        if (verified.isEmpty()) {
            return Optional.empty();
        }

        Claims claims = verified.get();
        UUID userId;
        try {
            userId = parseOptionalUserId(claims);
        } catch (IllegalArgumentException ex) {
            log.warn("Rejected JWT with invalid '{}' claim [jti={}]: {}",
                    CLAIM_USER_ID, claims.getId(), ex.getMessage());
            return Optional.empty();
        }

        String rawEmail = claims.get(CLAIM_EMAIL, String.class);
        String email = StringUtils.hasText(rawEmail) ? rawEmail.trim() : null;
        Set<String> roles = extractRoles(claims);

        return Optional.of(new AuthenticatedUser(
                userId,
                claims.getSubject(),
                email,
                claims.getId(),
                roles
        ));
    }

    /**
     * Verifies an {@code ACCESS} token in one pass and returns its raw {@link Claims}
     * (compatibility helper for callers that do not need an {@link AuthenticatedUser}).
     */
    public Optional<Claims> parseAndValidateAccessToken(String token) {
        return parseAndValidateToken(token, TOKEN_TYPE_ACCESS);
    }

    /**
     * Verifies a {@code REFRESH} token in one pass (replaces {@code user-service}'s
     * prior 3-pass parsing in {@code refreshToken(...)}).
     */
    public Optional<Claims> parseAndValidateRefreshToken(String token) {
        return parseAndValidateToken(token, TOKEN_TYPE_REFRESH);
    }

    /**
     * Strictly parses and verifies a signed HS256 JWT, propagating {@link JwtException}
     * (expired, malformed, tampered, or unexpected algorithm) to callers such as
     * {@link #blacklistToken(String)} or MVC exception handlers.
     */
    public Claims parseSignedClaims(String token) {
        if (!StringUtils.hasText(token)) {
            throw new MalformedJwtException("JWT must not be blank");
        }
        Jws<Claims> jws = jwtParser.parseSignedClaims(token.trim());
        String algorithm = jws.getHeader().getAlgorithm();
        if (!EXPECTED_ALGORITHM.equals(algorithm)) {
            throw new UnsupportedJwtException(
                    "Unsupported JWT algorithm '" + algorithm + "'; expected " + EXPECTED_ALGORITHM);
        }
        return jws.getPayload();
    }

    private Optional<Claims> parseAndValidateToken(String token, String expectedType) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }

        final Claims claims;
        try {
            claims = parseSignedClaims(token);
        } catch (JwtException | IllegalArgumentException ex) {
            // Never log the raw JWT string; keep diagnostic detail strictly server-side
            log.warn("JWT signature/expiry validation failed: {}", ex.getMessage());
            return Optional.empty();
        }

        String tokenType = claims.get(CLAIM_TYPE, String.class);
        if (!expectedType.equals(tokenType)) {
            log.warn("Rejected JWT with unexpected type [expected={}, actual={}]",
                    expectedType, tokenType);
            return Optional.empty();
        }

        String username = claims.getSubject();
        String jti = claims.getId();
        if (!StringUtils.hasText(username) || !StringUtils.hasText(jti)) {
            log.warn("Rejected JWT missing required 'sub' or 'jti' claim");
            return Optional.empty();
        }

        if (isBlacklisted(jti)) {
            log.debug("Rejected blacklisted JWT [jti={}]", jti);
            return Optional.empty();
        }

        return Optional.of(claims);
    }

    // ── Claim Extraction Helpers ──────────────────────────────────────────────

    /**
     * Extracts normalized, immutable role strings (e.g., {@code "ROLE_USER"}) from a
     * verified {@link Claims} payload without re-parsing the token.
     */
    public Set<String> extractRoles(Claims claims) {
        Object rawRoles = claims.get(CLAIM_ROLES);
        if (!(rawRoles instanceof Collection<?> roleItems) || roleItems.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (Object item : roleItems) {
            if (item instanceof String role && StringUtils.hasText(role)) {
                normalized.add(role.trim());
            }
        }
        return Collections.unmodifiableSet(normalized);
    }

    /**
     * Converts the {@code roles} claim directly into Spring Security authorities.
     */
    public List<SimpleGrantedAuthority> extractAuthorities(Claims claims) {
        return extractRoles(claims).stream()
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    private UUID parseOptionalUserId(Claims claims) {
        Object rawUserId = claims.get(CLAIM_USER_ID);
        if (rawUserId == null) {
            return null;
        }
        if (!(rawUserId instanceof String userIdText)) {
            throw new IllegalArgumentException("Claim must be a UUID string");
        }
        if (!StringUtils.hasText(userIdText)) {
            return null;
        }
        return UUID.fromString(userIdText.trim());
    }

    private List<String> extractNormalizedAuthorities(UserDetails userDetails) {
        Collection<? extends GrantedAuthority> authorities = userDetails.getAuthorities();
        if (authorities == null || authorities.isEmpty()) {
            return List.of();
        }
        return authorities.stream()
                .filter(Objects::nonNull)
                .map(GrantedAuthority::getAuthority)
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    // ── Logout Blacklisting ───────────────────────────────────────────────────

    /**
     * Revokes a valid, unexpired token in the configured {@link TokenBlacklist} store
     * until its exact natural expiration instant.
     *
     * <p>Parses once (throws {@link JwtException} on tampered, malformed, or expired
     * tokens) and preserves millisecond precision via {@link Duration#ofMillis(long)}
     * so tokens with under 1 second remaining are still revoked immediately. Store write
     * failures intentionally propagate so {@code /logout} never falsely reports success.</p>
     */
    public void blacklistToken(String token) {
        Claims claims = parseSignedClaims(token);

        String jti = claims.getId();
        if (!StringUtils.hasText(jti)) {
            throw new MalformedJwtException("JWT is missing required 'jti' claim");
        }

        Date expiration = claims.getExpiration();
        if (expiration == null) {
            throw new MalformedJwtException("JWT is missing required 'exp' claim");
        }

        if (!properties.blacklistEnabled()) {
            log.debug("JWT blacklist is disabled; skipping revocation for jti={}", jti);
            return;
        }

        long remainingMs = expiration.getTime() - clock.millis();
        if (remainingMs > 0) {
            tokenBlacklist.blacklist(jti, Duration.ofMillis(remainingMs));
            log.debug("Blacklisted JWT jti={} for {} ms", jti, remainingMs);
        }
    }

    /**
     * Checks whether the given token ID ({@code jti}) has been revoked.
     * Honors {@code jwt.blacklist-enabled} and {@code jwt.fail-open-on-redis-error}
     * consistently across all services.
     */
    public boolean isBlacklisted(String jti) {
        if (!properties.blacklistEnabled() || !StringUtils.hasText(jti)) {
            return false;
        }
        try {
            return tokenBlacklist.isBlacklisted(jti);
        } catch (RuntimeException ex) {
            if (properties.failOpenOnRedisError()) {
                log.warn("Token blacklist check failed; failing open to stateless JWT validity: {}",
                        ex.getMessage());
                return false;
            }
            log.error("Token blacklist check failed; rejecting request (fail-closed mode): {}",
                    ex.getMessage());
            throw ex;
        }
    }

    // ── Blacklist Store SPI (decouples from Redis classpath) ──────────────────

    /**
     * Pluggable revocation store for logged-out token IDs ({@code jti}).
     * Implemented using {@code StringRedisTemplate} ({@code hasKey} + TTL {@code set})
     * inside {@code CommonSecurityAutoConfiguration} when Redis is on the classpath.
     */
    public interface TokenBlacklist {

        /** Fallback no-op store used when Redis is absent or in standalone unit tests. */
        TokenBlacklist NOOP = new TokenBlacklist() {
            @Override
            public boolean isBlacklisted(String jti) {
                return false;
            }

            @Override
            public void blacklist(String jti, Duration ttl) {
                // Intentionally empty when no backing store is configured
            }
        };

        /** Returns {@code true} if the given {@code jti} is currently revoked. */
        boolean isBlacklisted(String jti);

        /** Marks the given {@code jti} as revoked for the specified TTL duration. */
        void blacklist(String jti, Duration ttl);
    }
}
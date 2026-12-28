package com.orderpulse.user_service.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * JWT Service responsible for the full token lifecycle:
 * <ul>
 *   <li>Generating signed Access tokens (short-lived) and Refresh tokens (long-lived)</li>
 *   <li>Extracting standard and custom claims from incoming tokens</li>
 *   <li>Validating tokens (signature integrity, username match, expiry, and logout blacklist)</li>
 *   <li>Blacklisting tokens in Redis on logout using their unique JTI (JWT ID)</li>
 * </ul>
 */
@Slf4j
@Service
public class JwtService {

    // Raw secret string from Config Server / .env (must be >= 32 characters for HS256)
    @Value("${jwt.secret}")
    private String jwtSecret;

    // Short lifetime for access tokens (e.g., 15 min = 900000 ms, or 1 hr = 3600000 ms)
    @Value("${jwt.access-token-expiry-ms}")
    private long accessTokenExpiryMs;

    // Longer lifetime for refresh tokens (e.g., 7 days = 604800000 ms)
    @Value("${jwt.refresh-token-expiry-ms}")
    private long refreshTokenExpiryMs;

    // Redis key namespace prefix to keep blacklisted tokens organized (e.g., "token:blacklist:")
    @Value("${redis.prefix.token-blacklist}")
    private String blacklistPrefix;

    // Redis client used to store and look up logged-out token IDs (JTIs) with TTL
    private final StringRedisTemplate redisTemplate;

    public JwtService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    // ── Token Generation ──────────────────────────────────────────────────────

    /**
     * Generates a short-lived ACCESS token with no extra custom claims.
     */
    public String generateAccessToken(UserDetails userDetails) {
        return generateAccessToken(new HashMap<>(), userDetails);
    }

    /**
     * Generates a short-lived ACCESS token with optional extra claims (e.g., userId, email).
     */
    public String generateAccessToken(Map<String, Object> extraClaims, UserDetails userDetails) {
        return buildToken(extraClaims, userDetails, accessTokenExpiryMs, "ACCESS");
    }

    /**
     * Generates a long-lived REFRESH token used only to obtain a new ACCESS token.
     */
    public String generateRefreshToken(UserDetails userDetails) {
        return buildToken(new HashMap<>(), userDetails, refreshTokenExpiryMs, "REFRESH");
    }

    /**
     * Core token builder shared by both ACCESS and REFRESH token generators.
     *
     * @param extraClaims Custom key-value pairs to include in the JWT payload
     * @param userDetails Authenticated Spring Security user
     * @param expiryMs    Token lifetime in milliseconds
     * @param tokenType   "ACCESS" or "REFRESH" so filters can tell them apart
     * @return Compact signed JWT string (header.payload.signature)
     */
    private String buildToken(Map<String, Object> extraClaims,
                              UserDetails userDetails,
                              long expiryMs,
                              String tokenType) {
        long nowMs = System.currentTimeMillis();
        Date now = new Date(nowMs);
        Date expiry = new Date(nowMs + expiryMs);

        // Flatten GrantedAuthority objects into clean strings (e.g., ["ROLE_USER"])
        // so downstream services and the frontend don't have to unwrap {"authority": "..."}
        List<String> roles = userDetails.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();

        Map<String, Object> claims = new HashMap<>(extraClaims);
        claims.put("type", tokenType);
        claims.put("roles", roles);

        return Jwts.builder()
                .claims(claims)
                .subject(userDetails.getUsername())   // 'sub': unique username
                .id(UUID.randomUUID().toString())     // 'jti': unique token ID for Redis logout blacklist
                .issuedAt(now)                        // 'iat': when token was created
                .expiration(expiry)                   // 'exp': when token expires
                .signWith(getSigningKey(), Jwts.SIG.HS256)
                .compact();
    }

    // ── Claims Extraction ─────────────────────────────────────────────────────

    /**
     * Reads the username ('sub' claim) from a signed JWT.
     */
    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    /**
     * Reads the unique token ID ('jti' claim) used for Redis blacklisting.
     */
    public String extractTokenId(String token) {
        return extractClaim(token, Claims::getId);
    }

    /**
     * Generic helper to extract any single claim using a resolver function.
     */
    public <T> T extractClaim(String token, Function<Claims, T> resolver) {
        return resolver.apply(extractAllClaims(token));
    }

    /**
     * Verifies the HMAC signature and returns the full JWT payload claims.
     * Throws JwtException if the token is expired, malformed, or tampered with.
     */
    private Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * Derives the HMAC-SHA256 SecretKey directly from the UTF-8 bytes of jwt.secret.
     */
    private SecretKey getSigningKey() {
        byte[] keyBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        return Keys.hmacShaKeyFor(keyBytes);
    }

    // ── Validation ────────────────────────────────────────────────────────────

    /**
     * Checks that the token:
     * 1. Has a valid signature and belongs to the expected user
     * 2. Has not passed its expiration time
     * 3. Has not been blacklisted in Redis (e.g., after logout)
     */
    public boolean isTokenValid(String token, UserDetails userDetails) {
        try {
            String username = extractUsername(token);
            return username.equals(userDetails.getUsername())
                    && !isTokenExpired(token)
                    && !isBlacklisted(token);
        } catch (JwtException | IllegalArgumentException ex) {
            log.warn("JWT validation failed: {}", ex.getMessage());
            return false;
        }
    }

    private boolean isTokenExpired(String token) {
        return extractClaim(token, Claims::getExpiration).before(new Date());
    }

    // ── Blacklisting (Logout) ─────────────────────────────────────────────────

    /**
     * Blacklists a token in Redis until it would naturally expire.
     * On logout, storing the token's JTI with a matching TTL guarantees that:
     * - The logged-out token is rejected immediately on subsequent requests.
     * - Redis automatically evicts the key once the token expires (zero memory leak).
     */
    public void blacklistToken(String token) {
        try {
            String jti = extractTokenId(token);
            Date expiration = extractClaim(token, Claims::getExpiration);
            long ttlSeconds = (expiration.getTime() - System.currentTimeMillis()) / 1000;

            if (ttlSeconds > 0) {
                redisTemplate.opsForValue()
                        .set(blacklistPrefix + jti, "true", Duration.ofSeconds(ttlSeconds));
                log.debug("Token JTI {} blacklisted for {} seconds", jti, ttlSeconds);
            }
        } catch (JwtException ex) {
            log.warn("Could not blacklist token: {}", ex.getMessage());
        }
    }

    /**
     * Checks whether the token's JTI exists in the Redis blacklist.
     * Fails open (returns false) only if Redis is temporarily unreachable.
     */
    public boolean isBlacklisted(String token) {
        try {
            String jti = extractTokenId(token);
            return Boolean.TRUE.toString().equals(
                    redisTemplate.opsForValue().get(blacklistPrefix + jti));
        } catch (Exception ex) {
            log.warn("Redis blacklist check failed, allowing fallback validation: {}", ex.getMessage());
            return false;
        }
    }
}
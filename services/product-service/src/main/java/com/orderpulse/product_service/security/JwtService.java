package com.orderpulse.product_service.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * Verify-only stateless JWT service for {@code product-service}.
 *
 * <p>Consumes HS256 {@code ACCESS} tokens minted by {@code user-service} using the shared
 * {@code jwt.secret} (UTF-8 bytes) and {@code orderpulse:blacklist:<jti>} Redis namespace.
 * Intentionally omits token generation, refresh expiry config, and {@code UserDetailsService}
 * lookups so {@code product-service} stays completely decoupled from {@code user_db}.
 */
@Slf4j
@Service
public class JwtService {

    private static final String CLAIM_TYPE = "type";
    private static final String CLAIM_ROLES = "roles";
    private static final String TOKEN_TYPE_ACCESS = "ACCESS";

    // Pre-built once at startup; JwtParser in jjwt 0.12.x is immutable and thread-safe
    private final JwtParser jwtParser;

    // Shared Redis key prefix matching user-service (e.g., "orderpulse:blacklist:")
    private final String blacklistPrefix;

    // Auto-configured by Spring Boot using spring.data.redis.* (with REDIS_PASSWORD)
    private final StringRedisTemplate redisTemplate;

    public JwtService(
            @Value("${jwt.secret}") String jwtSecret,
            @Value("${redis.prefix.token-blacklist}") String blacklistPrefix,
            StringRedisTemplate redisTemplate) {
        if (!StringUtils.hasText(jwtSecret)) {
            throw new IllegalArgumentException("jwt.secret must not be blank");
        }
        // Uses UTF-8 bytes directly (not Base64) to match user-service byte-for-byte.
        // Keys.hmacShaKeyFor also fails fast at startup if the secret is under 32 bytes (256 bits).
        SecretKey signingKey = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));

        this.jwtParser = Jwts.parser()
                .verifyWith(signingKey)
                .build();
        this.blacklistPrefix = blacklistPrefix;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Parses, verifies, and validates an incoming Bearer token in a single cryptographic pass.
     *
     * <p>Enforces:
     * <ol>
     *   <li>Valid HS256 signature and unexpired {@code exp} (checked by {@link JwtParser})</li>
     *   <li>{@code type} claim equals {@code "ACCESS"} (rejects {@code REFRESH} tokens)</li>
     *   <li>Non-blank {@code sub} (username) and {@code jti} (token ID)</li>
     *   <li>Token ID is not present in Redis logout blacklist</li>
     * </ol>
     *
     * @return verified {@link Claims} when valid, or {@link Optional#empty()} on any failure
     */
    public Optional<Claims> parseAndValidateAccessToken(String token) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }

        final Claims claims;
        try {
            claims = jwtParser.parseSignedClaims(token).getPayload();
        } catch (JwtException | IllegalArgumentException ex) {
            // Detailed cause stays strictly in server logs; client gets a generic 401
            log.warn("JWT signature/expiry validation failed: {}", ex.getMessage());
            return Optional.empty();
        }

        String tokenType = claims.get(CLAIM_TYPE, String.class);
        if (!TOKEN_TYPE_ACCESS.equals(tokenType)) {
            log.warn("Rejected non-ACCESS JWT [type={}]", tokenType);
            return Optional.empty();
        }

        String username = claims.getSubject();
        String jti = claims.getId();
        if (!StringUtils.hasText(username) || !StringUtils.hasText(jti)) {
            log.warn("Rejected JWT missing required sub or jti claim");
            return Optional.empty();
        }

        if (isBlacklisted(jti)) {
            log.debug("Rejected blacklisted JWT [jti={}]", jti);
            return Optional.empty();
        }

        return Optional.of(claims);
    }

    /**
     * Converts the flattened {@code roles} claim (e.g., {@code ["ROLE_ADMIN"]}) directly
     * into Spring Security authorities without re-parsing the token or querying {@code user_db}.
     */
    public List<SimpleGrantedAuthority> extractAuthorities(Claims claims) {
        Object rawRoles = claims.get(CLAIM_ROLES);
        if (!(rawRoles instanceof List<?> roleList)) {
            return List.of();
        }
        return roleList.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    /**
     * Checks whether the token's {@code jti} was revoked by {@code user-service} on logout.
     * Matches {@code user-service}'s fail-open availability trade-off if Redis blips temporarily.
     */
    private boolean isBlacklisted(String jti) {
        try {
            return Boolean.TRUE.toString().equals(
                    redisTemplate.opsForValue().get(blacklistPrefix + jti));
        } catch (Exception ex) {
            log.warn("Redis blacklist check failed; falling back to stateless JWT validity: {}",
                    ex.getMessage());
            return false;
        }
    }
}
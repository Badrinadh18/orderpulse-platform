package com.orderpulse.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.charset.StandardCharsets;

/**
 * Immutable, fail-fast configuration properties bound to the {@code jwt.*} namespace.
 *
 * <p><b>Existing Config Compatibility:</b></p>
 * <ul>
 *   <li>{@code jwt.secret} is required in every service (must be at least 32 UTF-8 bytes
 *       for HS256). Raw bytes are validated without trimming to match {@code user-service}
 *       and {@code product-service} byte-for-byte.</li>
 *   <li>{@code jwt.access-token-expiry-ms} and {@code jwt.refresh-token-expiry-ms} are
 *       optional so verify-only services ({@code product-service}, {@code order-service},
 *       {@code payment-service}, {@code notification-service}) start cleanly without them.
 *       Token-issuing services fail fast if they attempt to mint a token without configuring them.</li>
 *   <li>The Redis key prefix stays bound to your existing {@code redis.prefix.token-blacklist}
 *       property ({@code "orderpulse:blacklist:"}) in {@code CommonSecurityAutoConfiguration}
 *       to avoid duplicating configuration across two YAML paths.</li>
 * </ul>
 *
 * <p>Registered via {@code @EnableConfigurationProperties(JwtProperties.class)} in
 * {@code CommonSecurityAutoConfiguration} — intentionally omits {@code @Component} so it
 * is never accidentally double-registered.</p>
 */
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(
        String secret,
        Long accessTokenExpiryMs,
        Long refreshTokenExpiryMs,
        @DefaultValue("0") long clockSkewSeconds,
        @DefaultValue("true") boolean blacklistEnabled,
        @DefaultValue("true") boolean failOpenOnRedisError
) {

    /** HS256 (HMAC-SHA256) minimum key length mandated by RFC 7518 Section 3.2. */
    public static final int MIN_HS256_KEY_BYTES = 32;

    /**
     * Compact constructor validates all configured values at startup so misconfigurations
     * fail fast before the service begins accepting traffic.
     */
    public JwtProperties {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("jwt.secret must not be blank");
        }
        int secretByteLength = secret.getBytes(StandardCharsets.UTF_8).length;
        if (secretByteLength < MIN_HS256_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "jwt.secret must be at least " + MIN_HS256_KEY_BYTES
                            + " UTF-8 bytes (256 bits) for HS256; got " + secretByteLength + " byte(s)");
        }
        if (accessTokenExpiryMs != null && accessTokenExpiryMs <= 0) {
            throw new IllegalArgumentException(
                    "jwt.access-token-expiry-ms must be greater than 0; got " + accessTokenExpiryMs);
        }
        if (refreshTokenExpiryMs != null && refreshTokenExpiryMs <= 0) {
            throw new IllegalArgumentException(
                    "jwt.refresh-token-expiry-ms must be greater than 0; got " + refreshTokenExpiryMs);
        }
        if (clockSkewSeconds < 0) {
            throw new IllegalArgumentException(
                    "jwt.clock-skew-seconds must not be negative; got " + clockSkewSeconds);
        }
    }

    /**
     * Returns the configured access-token lifetime, failing fast if called inside
     * a service that did not configure {@code jwt.access-token-expiry-ms}.
     */
    public long requireAccessTokenExpiryMs() {
        if (accessTokenExpiryMs == null) {
            throw new IllegalStateException(
                    "jwt.access-token-expiry-ms must be configured to generate ACCESS tokens");
        }
        return accessTokenExpiryMs;
    }

    /**
     * Returns the configured refresh-token lifetime, failing fast if called inside
     * a service that did not configure {@code jwt.refresh-token-expiry-ms}.
     */
    public long requireRefreshTokenExpiryMs() {
        if (refreshTokenExpiryMs == null) {
            throw new IllegalStateException(
                    "jwt.refresh-token-expiry-ms must be configured to generate REFRESH tokens");
        }
        return refreshTokenExpiryMs;
    }

    /**
     * Redacts {@code secret} so accidental logging of this record never leaks the signing key.
     */
    @Override
    public String toString() {
        return "JwtProperties[secret=[REDACTED]"
                + ", accessTokenExpiryMs=" + accessTokenExpiryMs
                + ", refreshTokenExpiryMs=" + refreshTokenExpiryMs
                + ", clockSkewSeconds=" + clockSkewSeconds
                + ", blacklistEnabled=" + blacklistEnabled
                + ", failOpenOnRedisError=" + failOpenOnRedisError + ']';
    }
}
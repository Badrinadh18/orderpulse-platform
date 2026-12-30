package com.orderpulse.common.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.io.Serial;
import java.io.Serializable;
import java.security.Principal;
import java.util.*;

/**
 * Immutable authenticated principal populated into {@code SecurityContext} from a
 * verified {@code ACCESS} JWT issued by {@code user-service}.
 *
 * <p><b>JWT Claim Mapping (synced with {@code UserServiceImpl}):</b></p>
 * <ul>
 *   <li>{@code sub} &rarr; {@link #username()} (required)</li>
 *   <li>{@code jti} &rarr; {@link #jti()} (required — used for Redis logout blacklist)</li>
 *   <li>{@code roles} &rarr; {@link #roles()} (normalized, immutable {@code Set<String>})</li>
 *   <li>{@code userId} &rarr; {@link #userId()} (UUID; present on {@code ACCESS} tokens)</li>
 *   <li>{@code email} &rarr; {@link #email()} (present on {@code ACCESS} tokens)</li>
 * </ul>
 *
 * <p><b>Design Choices:</b></p>
 * <ul>
 *   <li>Implements {@link Principal} so {@code Authentication.getName()} returns
 *       {@code username} instead of the record's {@code toString()} output.</li>
 *   <li>{@code userId} and {@code email} are nullable here so services that only need
 *       username/roles remain compatible with legacy or minimal test tokens; callers
 *       persisting snapshots (e.g., {@code order-service}) use {@link #requireUserId()}
 *       and {@link #requireEmail()} to fail fast with a clear error.</li>
 *   <li>Keeps role helpers generic ({@link #hasRole}, {@link #hasAnyRole}) rather than
 *       hardcoding domain role names inside {@code common-security}.</li>
 * </ul>
 */
public record AuthenticatedUser(
        UUID userId,
        String username,
        String email,
        String jti,
        Set<String> roles
) implements Principal, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private static final String ROLE_PREFIX = "ROLE_";

    /**
     * Compact constructor validates required identity fields and defensively copies
     * {@code roles} into an unmodifiable, insertion-ordered, {@link Serializable} set.
     */
    public AuthenticatedUser {
        username = requireNonBlank(username, "username");
        jti = requireNonBlank(jti, "jti");
        email = normalizeOptional(email);
        roles = normalizeRoles(roles);
    }

    /**
     * Returns {@code username} so Spring Security's {@code Authentication.getName()}
     * and servlet request {@code getUserPrincipal().getName()} stay consistent across
     * all OrderPulse services.
     */
    @Override
    public String getName() {
        return username;
    }

    // ── Required-Claim Accessors (match JwtProperties.require* pattern) ───────

    /**
     * Returns the caller's {@code userId}, failing fast if the verified token omitted it.
     * Used by {@code order-service} when populating {@code orders.user_id} or scoping queries.
     */
    public UUID requireUserId() {
        if (userId == null) {
            throw new IllegalStateException(
                    "Authenticated JWT is missing required 'userId' claim for user '" + username + "'");
        }
        return userId;
    }

    /**
     * Returns the caller's email snapshot, failing fast if the verified token omitted it.
     * Used by {@code order-service} when populating {@code orders.user_email}.
     */
    public String requireEmail() {
        if (email == null) {
            throw new IllegalStateException(
                    "Authenticated JWT is missing required 'email' claim for user '" + username + "'");
        }
        return email;
    }

    // ── Authorization & Ownership Helpers ─────────────────────────────────────

    /**
     * Converts normalized role strings (e.g., {@code "ROLE_ADMIN"}) into Spring Security
     * {@link SimpleGrantedAuthority} instances for {@code UsernamePasswordAuthenticationToken}.
     */
    public List<SimpleGrantedAuthority> toAuthorities() {
        return roles.stream()
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    /**
     * Checks whether this user holds the specified role. Accepts either {@code "ADMIN"}
     * or {@code "ROLE_ADMIN"} consistently with Spring Security's {@code hasRole} convention.
     */
    public boolean hasRole(String role) {
        if (role == null || role.isBlank()) {
            return false;
        }
        String trimmed = role.trim();
        String prefixed = trimmed.startsWith(ROLE_PREFIX) ? trimmed : ROLE_PREFIX + trimmed;
        return roles.contains(trimmed) || roles.contains(prefixed);
    }

    /**
     * Checks whether this user holds at least one of the specified roles
     * (e.g., {@code currentUser.hasAnyRole("ADMIN", "MANAGER")}).
     */
    public boolean hasAnyRole(String... candidateRoles) {
        if (candidateRoles == null || candidateRoles.length == 0) {
            return false;
        }
        for (String role : candidateRoles) {
            if (hasRole(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Null-safe resource ownership check (e.g., {@code currentUser.isOwner(order.getUserId())}).
     */
    public boolean isOwner(UUID ownerUserId) {
        return userId != null && ownerUserId != null && userId.equals(ownerUserId);
    }

    // ── PII-Safe Logging ──────────────────────────────────────────────────────

    /**
     * Redacts {@code email} so debug/audit logs never leak customer PII while keeping
     * {@code userId}, {@code username}, {@code jti}, and {@code roles} traceable.
     */
    @Override
    public String toString() {
        return "AuthenticatedUser[userId=" + userId
                + ", username=" + username
                + ", email=[REDACTED]"
                + ", jti=" + jti
                + ", roles=" + roles + ']';
    }

    // ── Normalization Helpers ─────────────────────────────────────────────────

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static Set<String> normalizeRoles(Collection<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return Set.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String role : rawRoles) {
            if (Objects.nonNull(role) && !role.isBlank()) {
                cleaned.add(role.trim());
            }
        }
        return Collections.unmodifiableSet(cleaned);
    }
}
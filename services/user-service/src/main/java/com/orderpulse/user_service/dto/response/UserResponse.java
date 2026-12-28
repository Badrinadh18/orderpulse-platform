package com.orderpulse.user_service.dto.response;

import com.orderpulse.user_service.entity.Role;
import com.orderpulse.user_service.entity.User;

import java.time.Instant;
import java.util.UUID;

/**
 * Reusable public representation of a user account.
 *
 * <p>Used both standalone (e.g., {@code GET /api/v1/users/me}, {@code GET /api/v1/admin/users})
 * and embedded inside {@link AuthResponse}.
 *
 * <p>Deliberately excludes {@code passwordHash} and internal security state
 * like {@code accountNonLocked}.
 */
public record UserResponse(

        // Matches native PostgreSQL UUID in V1__init_users.sql and common-lib events
        UUID id,
        String username,
        String email,
        String firstName,
        String lastName,
        String phone,
        Role role,
        boolean enabled,

        // Matches TIMESTAMPTZ (UTC) in V1__init_users.sql and User.java
        Instant createdAt
) {

    /**
     * Static mapper to convert a JPA {@link User} entity into a safe {@link UserResponse}.
     */
    public static UserResponse from(User user) {
        return new UserResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getFirstName(),
                user.getLastName(),
                user.getPhone(),
                user.getRole(),
                user.isEnabled(),
                user.getCreatedAt()
        );
    }
}
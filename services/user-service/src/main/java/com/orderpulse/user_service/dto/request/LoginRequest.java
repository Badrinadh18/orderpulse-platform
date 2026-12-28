package com.orderpulse.user_service.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for {@code POST /api/v1/auth/login}.
 *
 * <p>Uses a Java {@code record} for immutability and clean JSON deserialization.
 * The {@code identifier} field accepts an email address, phone number, or username,
 * matching {@code UserRepository.findByEmailOrPhoneOrUsername(...)}.
 */
public record LoginRequest(

        // Accepts email (max 200), username (max 50), or phone number (10 digits)
        @NotBlank(message = "Email, phone number, or username is required")
        @Size(max = 200, message = "Identifier must not exceed 200 characters")
        String identifier,

        // Only @NotBlank is enforced on login (no complexity regex) so existing
        // users can always sign in even if password policy changes later
        @NotBlank(message = "Password is required")
        @Size(max = 100, message = "Password must not exceed 100 characters")
        String password
) {}
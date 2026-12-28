package com.orderpulse.user_service.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request payload for {@code POST /api/v1/auth/register}.
 *
 * <p>Uses a Java {@code record} for immutability and clean JSON deserialization.
 * Deliberately excludes {@code role}, {@code enabled}, and {@code accountNonLocked}
 * so callers cannot escalate their own privileges during signup.
 */
public record RegisterRequest(

        // Unique login handle (matches VARCHAR(50) in V1__init_users.sql)
        @NotBlank(message = "Username is required")
        @Size(min = 3, max = 50, message = "Username must be between 3 and 50 characters")
        String username,

        // Validated email address (matches VARCHAR(200) in V1__init_users.sql)
        @NotBlank(message = "Email is required")
        @Email(message = "Email must be a valid email address")
        @Size(max = 200, message = "Email must not exceed 200 characters")
        String email,

        // Plain-text password received over HTTPS; immediately BCrypt-hashed in AuthService
        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 100, message = "Password must be between 8 and 100 characters")
        @Pattern(regexp = "^(?=.*[A-Z])(?=.*[0-9]).*$", message = "Password must contain at least one uppercase letter and one digit")
        String password,

        // Optional first name
        @Size(max = 100, message = "First name must not exceed 100 characters")
        String firstName,

        // Optional last name
        @Size(max = 100, message = "Last name must not exceed 100 characters")
        String lastName,

        // Required unique phone number (digits with optional leading +)
        @NotBlank(message = "Phone number is required")
        @Pattern(regexp = "^\\+?[0-9]{10,13}$", message = "Phone number must contain 10 digits")
        String phone
) {}

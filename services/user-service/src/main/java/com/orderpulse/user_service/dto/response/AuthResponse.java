package com.orderpulse.user_service.dto.response;

import com.orderpulse.user_service.entity.User;

/**
 * Response payload returned inside {@code ApiResponse<AuthResponse>}
 * for {@code POST /api/v1/auth/register}, {@code /login}, and {@code /refresh}.
 */
public record AuthResponse(

        // Short-lived JWT sent in 'Authorization: Bearer <accessToken>' on every API call
        String accessToken,

        // Long-lived JWT used strictly to request a new access token via /auth/refresh
        String refreshToken,

        // Standard OAuth2 token scheme indicator (always "Bearer")
        String tokenType,

        // Access token lifetime in milliseconds so the frontend knows when to refresh
        long expiresInMs,

        // Embedded reusable UserResponse so the frontend immediately has user profile + role
        UserResponse user
) {

    private static final String DEFAULT_TOKEN_TYPE = "Bearer";

    /**
     * Factory method to construct a consistent {@link AuthResponse}
     * without repeating boilerplate inside {@code AuthService}.
     */
    public static AuthResponse of(String accessToken,
                                  String refreshToken,
                                  long expiresInMs,
                                  User user) {
        return new AuthResponse(
                accessToken,
                refreshToken,
                DEFAULT_TOKEN_TYPE,
                expiresInMs,
                UserResponse.from(user)
        );
    }
}
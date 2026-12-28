package com.orderpulse.user_service.controller;

import com.orderpulse.user_service.dto.request.LoginRequest;
import com.orderpulse.user_service.dto.request.RegisterRequest;
import com.orderpulse.user_service.dto.response.AuthResponse;
import com.orderpulse.user_service.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller handling public authentication lifecycle endpoints.
 *
 * <p>All paths under {@code /api/v1/auth/**} are permitted by {@code SecurityConfig}
 * and routed through {@code api-gateway} (port 9000) to {@code user-service} (port 9001).
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "JWT-based auth:Register, login, refresh token, and logout endpoints")
public class AuthController {

    private static final String BEARER_PREFIX = "Bearer ";

    private final UserService userService;

    /**
     * Registers a new customer account (always assigned ROLE_USER)
     * and returns initial access + refresh JWTs.
     */
    @PostMapping("/register")
    @Operation(summary = "Register a new user account")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        log.info("POST /api/v1/auth/register – username={}", request.username());
        AuthResponse response = userService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Authenticates an existing user using email, phone number, OR username
     * and returns a fresh access + refresh JWT pair.
     */
    @PostMapping("/login")
    @Operation(summary = "Authenticate user and issue JWT tokens")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        log.info("POST /api/v1/auth/login – identifier={}", request.identifier());
        AuthResponse response = userService.login(request);
        return ResponseEntity.ok(response);
    }

    /**
     * Exchanges a valid REFRESH token for a new short-lived ACCESS token.
     * Clients should pass the refresh token in the Authorization header as:
     * {@code Authorization: Bearer <refreshToken>}
     */
    @PostMapping("/refresh")
    @Operation(summary = "Refresh an expired access token using a valid refresh token")
    public ResponseEntity<AuthResponse> refresh(@RequestHeader(HttpHeaders.AUTHORIZATION) String authHeader) {
        String refreshToken = extractBearerToken(authHeader);
        log.debug("POST /api/v1/auth/refresh – processing refresh token");
        AuthResponse response = userService.refreshToken(refreshToken);
        return ResponseEntity.ok(response);
    }

    /**
     * Logs out the current user by blacklisting the access token's JTI in Redis
     * until the token's natural expiration time.
     */
    @PostMapping("/logout")
    @Operation(summary = "Logout and blacklist the current access token")
    public ResponseEntity<Void> logout(
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authHeader) {
        String accessToken = extractBearerToken(authHeader);
        log.info("POST /api/v1/auth/logout – blacklisting access token");
        userService.logout(accessToken);
        return ResponseEntity.noContent().build();
    }

    /**
     * Strips the "Bearer " prefix from the Authorization header.
     * Throws IllegalArgumentException if the header is missing or malformed.
     */
    private String extractBearerToken(String authHeader) {
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            throw new IllegalArgumentException("Authorization header must start with 'Bearer '");
        }
        return authHeader.substring(BEARER_PREFIX.length()).trim();
    }
}
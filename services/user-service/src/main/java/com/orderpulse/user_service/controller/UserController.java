package com.orderpulse.user_service.controller;

import com.orderpulse.user_service.dto.response.UserResponse;
import com.orderpulse.user_service.entity.User;
import com.orderpulse.user_service.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * REST controller for protected user profile management endpoints.
 *
 * <p>All endpoints under {@code /api/v1/users/**} require a valid ACCESS JWT
 * (enforced by {@code SecurityConfig} and {@code JwtAuthenticationFilter}).
 * Fine-grained access is applied via {@code @PreAuthorize} for 3-tier RBAC:
 * {@code ROLE_USER}, {@code ROLE_MANAGER}, and {@code ROLE_ADMIN}.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@SecurityRequirement(name = "Bearer Authentication")
@Tag(name = "Users", description = "Protected user profile management endpoints")
public class UserController {

    private final UserService userService;

    /**
     * Returns the currently authenticated user's own profile.
     * Useful for frontend session hydration right after page reload.
     */
    @GetMapping("/me")
    @Operation(summary = "Get current authenticated user's profile")
    public ResponseEntity<UserResponse> getCurrentUser(@AuthenticationPrincipal User currentUser) {
        log.debug("GET /api/v1/users/me – userId={}", currentUser.getId());
        return ResponseEntity.ok(userService.getUserById(currentUser.getId()));
    }

    /**
     * Lists all registered users.
     * Restricted to ADMIN and MANAGER roles.
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    @Operation(summary = "List all users [ADMIN or MANAGER]")
    public ResponseEntity<List<UserResponse>> getAllUsers() {
        log.info("GET /api/v1/users – listing all users");
        return ResponseEntity.ok(userService.getAllUsers());
    }

    /**
     * Retrieves a single user profile by UUID.
     * Prevents horizontal privilege escalation: a ROLE_USER can only view their own profile.
     */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER') or #id == authentication.principal.id")
    @Operation(summary = "Get user by ID [ADMIN, MANAGER, or self]")
    public ResponseEntity<UserResponse> getUserById(@PathVariable UUID id) {
        log.debug("GET /api/v1/users/{}", id);
        return ResponseEntity.ok(userService.getUserById(id));
    }

    /**
     * Permanently deletes a user account and evicts its Redis cache entry.
     * Restricted to ADMIN or the account owner.
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') or #id == authentication.principal.id")
    @Operation(summary = "Delete user by ID [ADMIN or self]")
    public ResponseEntity<Void> deleteUser(@PathVariable UUID id) {
        log.info("DELETE /api/v1/users/{}", id);
        userService.deleteUser(id);
        return ResponseEntity.noContent().build();
    }
}
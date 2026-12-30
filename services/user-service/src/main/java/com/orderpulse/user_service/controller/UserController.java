package com.orderpulse.user_service.controller;

import com.orderpulse.user_service.dto.response.UserResponse;
import com.orderpulse.user_service.entity.User;
import com.orderpulse.user_service.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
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
 * REST controller exposing protected user profile management endpoints.
 *
 * <p>Route layout and RBAC align with {@code SecurityConfig} and {@code JwtAuthenticationFilter}:
 * <ul>
 *   <li>Every endpoint under {@code /api/v1/users/**} requires a valid {@code ACCESS} JWT</li>
 *   <li>{@code GET /me} — any authenticated user (self profile hydration)</li>
 *   <li>{@code GET /} — {@code ROLE_ADMIN} or {@code ROLE_MANAGER}</li>
 *   <li>{@code GET /{id}} — {@code ROLE_ADMIN}, {@code ROLE_MANAGER}, or account owner (self)</li>
 *   <li>{@code DELETE /{id}} — {@code ROLE_ADMIN} or account owner (self)</li>
 * </ul>
 *
 * <p>Business rules, transaction boundaries, Redis caching, and {@code INFO}-level audit logs
 * belong in {@code UserServiceImpl}. Class-level {@code produces} is intentionally omitted so
 * {@code GlobalExceptionHandler} can negotiate {@code application/problem+json} on errors.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@SecurityRequirement(name = "Bearer Authentication")
@Tag(name = "Users", description = "Protected user profile management endpoints")
public class UserController {

    private final UserService userService;

    // ── Authenticated Self Read ───────────────────────────────────────────────

    /**
     * Returns the currently authenticated user's own profile.
     *
     * <p>Requires a valid {@code ACCESS} JWT (any role). Designed for frontend session
     * hydration after page reload without requiring the client to track its own UUID.
     *
     * @param currentUser authenticated {@link User} principal injected by Spring Security
     * @return {@code 200 OK} with the caller's {@link UserResponse}, or {@code 404} if the account no longer exists
     */
    @GetMapping("/me")
    @Operation(
            summary = "Get current authenticated user's profile",
            description = "Returns the profile of the authenticated caller identified by the Bearer ACCESS JWT."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Current user profile returned"),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Authenticated user account not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<UserResponse> getCurrentUser(@AuthenticationPrincipal User currentUser) {
        log.debug("GET /api/v1/users/me [userId={}]", currentUser.getId());
        return ResponseEntity.ok(userService.getUserById(currentUser.getId()));
    }

    // ── Management / Admin Reads ──────────────────────────────────────────────

    /**
     * Lists all registered user accounts.
     *
     * <p>Restricted to {@code ROLE_ADMIN} and {@code ROLE_MANAGER} via method-level
     * {@code @PreAuthorize} so standard customers cannot enumerate accounts.
     *
     * @return {@code 200 OK} with the list of all registered user profiles
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")
    @Operation(
            summary = "List all users",
            description = "Returns all registered user profiles. Requires ROLE_ADMIN or ROLE_MANAGER."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "User list returned"),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN or ROLE_MANAGER",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<List<UserResponse>> getAllUsers() {
        log.debug("GET /api/v1/users");
        return ResponseEntity.ok(userService.getAllUsers());
    }

    /**
     * Retrieves a single user profile by UUID.
     *
     * <p>Restricted to {@code ROLE_ADMIN}, {@code ROLE_MANAGER}, or the account owner.
     * The {@code #id == authentication.principal.id} expression prevents horizontal
     * privilege escalation by blocking {@code ROLE_USER} callers from reading other users.
     *
     * @param id target user UUID; malformed UUIDs map to {@code 400} via {@code GlobalExceptionHandler}
     * @return {@code 200 OK} with the matching {@link UserResponse}, or {@code 404} if not found
     */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER') or #id == authentication.principal.id")
    @Operation(
            summary = "Get user by ID",
            description = "Returns a single user profile by UUID. Allowed for ROLE_ADMIN, ROLE_MANAGER, or the account owner."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "User profile found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN, ROLE_MANAGER, or matching user ID",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "User not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<UserResponse> getUserById(
            @Parameter(description = "User UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable @Valid UUID id) {
        log.debug("GET /api/v1/users/{}", id);
        return ResponseEntity.ok(userService.getUserById(id));
    }

    // ── Account Deletion (Admin or Self) ──────────────────────────────────────

    /**
     * Permanently deletes a user account and evicts its Redis cache entry.
     *
     * <p>Restricted to {@code ROLE_ADMIN} or the account owner via
     * {@code #id == authentication.principal.id}. Managers cannot delete accounts.
     *
     * @param id UUID of the user account to delete
     * @return {@code 204 No Content} once deleted, or {@code 404} if no user exists with {@code id}
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') or #id == authentication.principal.id")
    @Operation(
            summary = "Delete user by ID",
            description = "Permanently deletes a user account and evicts its Redis cache entry. Allowed for ROLE_ADMIN or the account owner."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "User deleted"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN or matching user ID",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "User not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<Void> deleteUser(
            @Parameter(description = "User UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id) {
        log.debug("DELETE /api/v1/users/{}", id);
        userService.deleteUser(id);
        return ResponseEntity.noContent().build();
    }
}
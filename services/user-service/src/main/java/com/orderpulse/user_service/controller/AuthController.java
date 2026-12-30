package com.orderpulse.user_service.controller;

import com.orderpulse.user_service.dto.request.LoginRequest;
import com.orderpulse.user_service.dto.request.RegisterRequest;
import com.orderpulse.user_service.dto.response.AuthResponse;
import com.orderpulse.user_service.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller handling the stateless JWT authentication lifecycle.
 *
 * <p>All paths under {@code /api/v1/auth/**} are permitted by {@code SecurityConfig} and
 * routed through {@code api-gateway} (port {@code 9000}) to {@code user-service} (port {@code 9001}):
 * <ul>
 *   <li>{@code /register} and {@code /login} — anonymous endpoints (no Bearer token required)</li>
 *   <li>{@code /refresh} — expects a valid {@code REFRESH} JWT in {@code Authorization: Bearer &lt;token&gt;}</li>
 *   <li>{@code /logout} — expects the current {@code ACCESS} JWT in {@code Authorization: Bearer &lt;token&gt;}</li>
 * </ul>
 *
 * <p>Password hashing, JWT minting, Redis JTI blacklisting, and {@code INFO}-level audit logs
 * belong in {@code UserServiceImpl}. Class-level {@code produces} is intentionally omitted so
 * {@code GlobalExceptionHandler} can negotiate {@code application/problem+json} on errors.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "JWT-based auth: Register, login, refresh token, and logout endpoints")
public class AuthController {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String BEARER_AUTH_SCHEME = "Bearer Authentication";

    private final UserService userService;

    // ── Anonymous Onboarding & Login ──────────────────────────────────────────

    /**
     * Registers a new customer account (always assigned {@code ROLE_USER}) and issues an
     * initial {@code ACCESS} + {@code REFRESH} JWT pair.
     *
     * <p>Public endpoint (no JWT required). Empty {@code @SecurityRequirements()} clears any
     * global Swagger padlock on this route.
     *
     * @param request validated registration payload
     * @return {@code 201 Created} with the issued {@link AuthResponse}
     */
    @PostMapping("/register")
    @SecurityRequirements()
    @Operation(
            summary = "Register a new user account",
            description = "Creates a new ROLE_USER account and returns initial access and refresh JWT tokens."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "User registered and tokens issued"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failed",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Username, email, or phone number already exists",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        log.debug("POST /api/v1/auth/register [username='{}']", request.username());
        AuthResponse response = userService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Authenticates an existing user using email, phone number, or username and issues
     * a fresh {@code ACCESS} + {@code REFRESH} JWT pair.
     *
     * <p>Public endpoint (no JWT required). Raw {@code identifier} (which may contain an
     * email address or phone number) is intentionally omitted from controller logs to avoid
     * writing PII to log aggregators.
     *
     * @param request validated login credentials
     * @return {@code 200 OK} with the issued {@link AuthResponse}, or {@code 401} on bad credentials
     */
    @PostMapping("/login")
    @SecurityRequirements()
    @Operation(
            summary = "Authenticate user and issue JWT tokens",
            description = "Authenticates using email, phone number, or username and returns a fresh access and refresh JWT pair."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Authentication succeeded and tokens issued"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failed",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Invalid credentials",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        log.debug("POST /api/v1/auth/login");
        AuthResponse response = userService.login(request);
        return ResponseEntity.ok(response);
    }

    // ── Token Lifecycle (Bearer Header Required) ──────────────────────────────

    /**
     * Exchanges a valid {@code REFRESH} JWT for a new short-lived {@code ACCESS} token.
     *
     * <p>Clients must pass {@code Authorization: Bearer &lt;refreshToken&gt;}. The raw header
     * parameter is hidden in OpenAPI so Swagger UI sends the token via its {@code Authorize}
     * button (OpenAPI 3 ignores explicit {@code Authorization} header parameters).
     *
     * @param authHeader raw HTTP {@code Authorization} header carrying the refresh token
     * @return {@code 200 OK} with the refreshed {@link AuthResponse}, {@code 400} if malformed/blank, or {@code 401} if invalid/expired
     */
    @PostMapping("/refresh")
    @SecurityRequirement(name = BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Refresh an expired access token",
            description = "Exchanges a valid REFRESH JWT (sent via Authorization: Bearer) for a new short-lived ACCESS token."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "New access token issued"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing, malformed, or blank Authorization header",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Invalid, expired, or non-REFRESH token",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<AuthResponse> refresh(
            @Parameter(hidden = true)
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authHeader) {
        String refreshToken = extractBearerToken(authHeader);
        log.debug("POST /api/v1/auth/refresh");
        AuthResponse response = userService.refreshToken(refreshToken);
        return ResponseEntity.ok(response);
    }

    /**
     * Logs out the caller by blacklisting the {@code ACCESS} token's JTI in Redis until
     * its natural expiration time.
     *
     * <p>Clients must pass {@code Authorization: Bearer &lt;accessToken&gt;}. Hidden from
     * Swagger UI parameter fields for the same OpenAPI 3 rule described on {@link #refresh}.
     *
     * @param authHeader raw HTTP {@code Authorization} header carrying the access token
     * @return {@code 204 No Content} once blacklisted, {@code 400} if malformed/blank, or {@code 401} if invalid/expired
     */
    @PostMapping("/logout")
    @SecurityRequirement(name = BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Logout and blacklist the current access token",
            description = "Blacklists the ACCESS token's JTI in Redis (sent via Authorization: Bearer) until its natural expiry."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Token blacklisted and caller logged out"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing, malformed, or blank Authorization header",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Invalid or expired access token",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<Void> logout(
            @Parameter(hidden = true)
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authHeader) {
        String accessToken = extractBearerToken(authHeader);
        log.debug("POST /api/v1/auth/logout");
        userService.logout(accessToken);
        return ResponseEntity.noContent().build();
    }

    // ── Header Parsing Helper ─────────────────────────────────────────────────

    /**
     * Extracts and strips the raw JWT following the {@code "Bearer "} prefix.
     *
     * @param authHeader raw {@code Authorization} header value
     * @return non-blank JWT string
     * @throws IllegalArgumentException if the header is missing, lacks the {@code "Bearer "} prefix, or has a blank token
     */
    private String extractBearerToken(String authHeader) {
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            throw new IllegalArgumentException("Authorization header must start with 'Bearer '");
        }
        String token = authHeader.substring(BEARER_PREFIX.length()).strip();
        if (token.isEmpty()) {
            throw new IllegalArgumentException("Bearer token must not be blank");
        }
        return token;
    }
}
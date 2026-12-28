package com.orderpulse.user_service.service.impl;

import com.orderpulse.user_service.dto.request.LoginRequest;
import com.orderpulse.user_service.dto.request.RegisterRequest;
import com.orderpulse.user_service.dto.response.AuthResponse;
import com.orderpulse.user_service.dto.response.UserResponse;
import com.orderpulse.user_service.entity.Role;
import com.orderpulse.user_service.entity.User;
import com.orderpulse.user_service.exception.DuplicateResourceException;
import com.orderpulse.user_service.exception.ResourceNotFoundException;
import com.orderpulse.user_service.repository.UserRepository;
import com.orderpulse.user_service.security.JwtService;
import com.orderpulse.user_service.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Production implementation of {@link UserService}.
 *
 * <p>Handles BCrypt password hashing, 3-tier role defaults ({@link Role#ROLE_USER}),
 * dual-token JWT issuance (ACCESS + REFRESH), Redis token blacklisting on logout,
 * and profile lookup caching with automatic eviction on update/delete.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final String REFRESH_TOKEN_TYPE = "REFRESH";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;

    @Value("${jwt.access-token-expiry-ms}")
    private long accessTokenExpiryMs;

    // ── Register ──────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest req) {
        String email = req.email().trim().toLowerCase();
        String username = req.username().trim();
        String phone = req.phone().trim();

        log.debug("register() – username={}, email={}", username, email);

        // Enforce all 3 unique indexes before hitting the DB for clean 409 error messages
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateResourceException("Email already registered: " + email);
        }
        if (userRepository.existsByUsername(username)) {
            throw new DuplicateResourceException("Username already taken: " + username);
        }
        if (userRepository.existsByPhone(phone)) {
            throw new DuplicateResourceException("Phone number already registered: " + phone);
        }

        // Always assign ROLE_USER on self-registration (prevents privilege escalation)
        User user = User.builder()
                .username(username)
                .email(email)
                .passwordHash(passwordEncoder.encode(req.password()))
                .firstName(req.firstName() != null ? req.firstName().trim() : null)
                .lastName(req.lastName() != null ? req.lastName().trim() : null)
                .phone(phone)
                .role(Role.ROLE_USER)
                .enabled(true)
                .accountNonLocked(true)
                .build();

        user = userRepository.save(user);
        log.info("User registered successfully: id={}, username={}", user.getId(), user.getUsername());

        return issueTokens(user);
    }

    // ── Login ─────────────────────────────────────────────────────────────────

    @Override
    public AuthResponse login(LoginRequest req) {
        String identifier = req.identifier().trim();
        log.debug("login() – identifier={}", identifier);

        // Delegates credential verification to DaoAuthenticationProvider + BCryptPasswordEncoder
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(identifier, req.password())
        );

        User user = userRepository.findByEmailOrPhoneOrUsername(identifier)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + identifier));

        log.info("User logged in successfully: id={}, role={}", user.getId(), user.getRole());
        return issueTokens(user);
    }

    // ── Refresh Token ─────────────────────────────────────────────────────────

    @Override
    public AuthResponse refreshToken(String refreshToken) {
        // Security guard: ensure the caller actually sent a REFRESH token, not an ACCESS token
        String tokenType = jwtService.extractClaim(refreshToken, claims -> claims.get("type", String.class));
        if (!REFRESH_TOKEN_TYPE.equals(tokenType)) {
            throw new IllegalArgumentException("Provided token is not a valid refresh token.");
        }

        String username = jwtService.extractUsername(refreshToken);
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        if (!user.isEnabled() || !user.isAccountNonLocked()) {
            throw new IllegalArgumentException("User account is disabled or locked.");
        }
        if (!jwtService.isTokenValid(refreshToken, user)) {
            throw new IllegalArgumentException("Refresh token is invalid, expired, or revoked.");
        }

        // Issue a fresh access token while keeping the valid refresh token
        String newAccessToken = jwtService.generateAccessToken(buildExtraClaims(user), user);
        return AuthResponse.of(newAccessToken, refreshToken, accessTokenExpiryMs, user);
    }

    // ── Logout ────────────────────────────────────────────────────────────────

    @Override
    public void logout(String accessToken) {
        jwtService.blacklistToken(accessToken);
        log.info("Access token blacklisted in Redis – user logged out");
    }

    // ── Queries ───────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = "users", key = "#id")
    public UserResponse getUserById(UUID id) {
        return UserResponse.from(findUserById(id));
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getUserByEmail(String email) {
        User user = userRepository.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + email));
        return UserResponse.from(user);
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getUserByPhone(String phone) {
        User user = userRepository.findByPhone(phone.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with phone number: " + phone));
        return UserResponse.from(user);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers() {
        return userRepository.findAll().stream()
                .map(UserResponse::from)
                .toList();
    }

    // ── Update / Delete ───────────────────────────────────────────────────────

    @Override
    @Transactional
    @CacheEvict(value = "users", key = "#id")
    public UserResponse updateUser(UUID id, RegisterRequest req) {
        User user = findUserById(id);

        if (req.firstName() != null) {
            user.setFirstName(req.firstName().trim());
        }
        if (req.lastName() != null) {
            user.setLastName(req.lastName().trim());
        }
        if (req.phone() != null) {
            String newPhone = req.phone().trim();
            if (!newPhone.equals(user.getPhone()) && userRepository.existsByPhone(newPhone)) {
                throw new DuplicateResourceException("Phone number already registered: " + newPhone);
            }
            user.setPhone(newPhone);
        }
        if (req.password() != null && !req.password().isBlank()) {
            user.setPasswordHash(passwordEncoder.encode(req.password()));
        }

        return UserResponse.from(userRepository.save(user));
    }

    @Override
    @Transactional
    @CacheEvict(value = "users", key = "#id")
    public void deleteUser(UUID id) {
        userRepository.delete(findUserById(id));
        log.info("User deleted and cache evicted: id={}", id);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private User findUserById(UUID id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: id=" + id));
    }

    /**
     * Embeds userId and email in the ACCESS token so downstream services
     * (order-service, payment-service) can identify the caller without querying user_db.
     */
    private Map<String, Object> buildExtraClaims(User user) {
        return Map.of(
                "userId", user.getId().toString(),
                "email", user.getEmail()
        );
    }

    private AuthResponse issueTokens(User user) {
        String accessToken = jwtService.generateAccessToken(buildExtraClaims(user), user);
        String refreshToken = jwtService.generateRefreshToken(user);
        return AuthResponse.of(accessToken, refreshToken, accessTokenExpiryMs, user);
    }
}
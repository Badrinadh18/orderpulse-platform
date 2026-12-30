package com.orderpulse.user_service.service.impl;

import com.orderpulse.common.exception.DuplicateResourceException;
import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.common.security.JwtTokenService;
import com.orderpulse.user_service.dto.request.LoginRequest;
import com.orderpulse.user_service.dto.request.RegisterRequest;
import com.orderpulse.user_service.dto.response.AuthResponse;
import com.orderpulse.user_service.dto.response.UserResponse;
import com.orderpulse.user_service.entity.Role;
import com.orderpulse.user_service.entity.User;
import com.orderpulse.user_service.repository.UserRepository;
import com.orderpulse.user_service.service.UserService;
import io.jsonwebtoken.Claims;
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
import java.util.UUID;

/**
 * Production implementation of {@link UserService}.
 *
 * <p>Handles BCrypt password hashing, 3-tier role defaults ({@link Role#ROLE_USER}),
 * dual-token JWT issuance (ACCESS + REFRESH) via shared {@link JwtTokenService},
 * Redis token blacklisting on logout, and profile lookup caching with automatic
 * eviction on update/delete.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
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
        // Single pass: verifies HS256 signature, exp, type=REFRESH, sub/jti, and Redis blacklist
        Claims claims = jwtTokenService.parseAndValidateRefreshToken(refreshToken)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Refresh token is invalid, expired, or revoked."));

        String username = claims.getSubject();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        if (!user.isEnabled() || !user.isAccountNonLocked()) {
            throw new IllegalArgumentException("User account is disabled or locked.");
        }

        // Issue a fresh ACCESS token with userId & email snapshot while keeping the valid REFRESH token
        String newAccessToken = jwtTokenService.generateAccessToken(
                user.getId(), user.getEmail(), user);
        return AuthResponse.of(newAccessToken, refreshToken, accessTokenExpiryMs, user);
    }

    // ── Logout ────────────────────────────────────────────────────────────────

    @Override
    public void logout(String accessToken) {
        // Single parse + millisecond-precision Redis TTL (fixes sub-second truncation bug)
        jwtTokenService.blacklistToken(accessToken);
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

    private AuthResponse issueTokens(User user) {
        String accessToken = jwtTokenService.generateAccessToken(
                user.getId(), user.getEmail(), user);
        String refreshToken = jwtTokenService.generateRefreshToken(user);
        return AuthResponse.of(accessToken, refreshToken, accessTokenExpiryMs, user);
    }
}
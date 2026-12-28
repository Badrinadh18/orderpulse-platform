package com.orderpulse.user_service.service;

import com.orderpulse.user_service.dto.request.LoginRequest;
import com.orderpulse.user_service.dto.request.RegisterRequest;
import com.orderpulse.user_service.dto.response.AuthResponse;
import com.orderpulse.user_service.dto.response.UserResponse;

import java.util.List;
import java.util.UUID;

/**
 * Service contract for user authentication, token lifecycle management,
 * and core user profile CRUD operations in {@code user-service}.
 */
public interface UserService {

    /** Registers a new standard user (ROLE_USER) and issues initial access + refresh tokens. */
    AuthResponse register(RegisterRequest request);

    /** Authenticates a user using email, phone number, or username and issues fresh tokens. */
    AuthResponse login(LoginRequest request);

    /** Validates a REFRESH token and issues a new short-lived ACCESS token. */
    AuthResponse refreshToken(String refreshToken);

    /** Blacklists the given ACCESS token's JTI in Redis until its natural expiration. */
    void logout(String accessToken);

    /** Retrieves a single user profile by primary key UUID. */
    UserResponse getUserById(UUID id);

    /** Retrieves a single user profile by unique email address. */
    UserResponse getUserByEmail(String email);

    /** Retrieves a single user profile by unique phone number. */
    UserResponse getUserByPhone(String phone);

    /** Returns all registered user profiles (intended for ADMIN/MANAGER endpoints). */
    List<UserResponse> getAllUsers();

    /** Updates mutable profile fields for the specified user. */
    UserResponse updateUser(UUID id, RegisterRequest request);

    /** Permanently deletes a user record and evicts its cached profile. */
    void deleteUser(UUID id);
}
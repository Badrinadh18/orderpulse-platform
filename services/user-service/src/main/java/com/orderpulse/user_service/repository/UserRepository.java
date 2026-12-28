package com.orderpulse.user_service.repository;

import com.orderpulse.user_service.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    // Used during login or profile lookup by email
    Optional<User> findByEmail(String email);

    // Used by Spring Security UserDetailsService during authentication
    Optional<User> findByUsername(String username);

    // Used during login or profile lookup by phone
    Optional<User> findByPhone(String phone);

    // Fast duplicate checks before inserting a new user on registration
    boolean existsByEmail(String email);
    boolean existsByUsername(String username);
    boolean existsByPhone(String phone);

    // Single flexible login query: lets users sign in using email, phone, OR username.
    // The @Param name MUST match the :placeholder name in the JPQL query exactly.
    @Query("""
           SELECT u FROM User u
           WHERE u.email = :identifier
              OR u.phone = :identifier
              OR u.username = :identifier
           """)
    Optional<User> findByEmailOrPhoneOrUsername(@Param("identifier") String identifier);
}
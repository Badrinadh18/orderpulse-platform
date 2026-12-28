package com.orderpulse.user_service.security;

import com.orderpulse.user_service.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bridges Spring Security with {@code user_db} via {@link UserRepository}.
 *
 * <p>Used in two places:
 * <ol>
 *   <li><b>Login:</b> {@code DaoAuthenticationProvider} calls this to fetch the user's
 *       stored BCrypt password hash and account status flags.</li>
 *   <li><b>Every protected request:</b> {@link JwtAuthenticationFilter} calls this
 *       to load the user's current roles and verify the account is still enabled/unlocked.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    /**
     * Loads a {@link UserDetails} object by email, phone number, OR username.
     *
     * <p>{@code @Transactional(readOnly = true)} optimizes the query in Hibernate
     * by skipping dirty-checking overhead since we are only reading the user record.
     *
     * @param identifier The email, phone number, or username provided at login or in the JWT 'sub' claim
     * @return The matching {@code User} entity (which implements {@link UserDetails})
     * @throws UsernameNotFoundException if no user matches the given identifier
     */
    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String identifier) throws UsernameNotFoundException {
        return userRepository.findByEmailOrPhoneOrUsername(identifier)
                .orElseThrow(() -> {
                    log.debug("Authentication lookup failed: no user found for identifier '{}'", identifier);
                    return new UsernameNotFoundException("User not found with identifier: " + identifier);
                });
    }
}
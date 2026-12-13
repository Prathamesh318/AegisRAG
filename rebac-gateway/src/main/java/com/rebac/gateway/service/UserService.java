package com.rebac.gateway.service;

import java.time.Instant;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import com.rebac.gateway.model.User;
import com.rebac.gateway.repository.UserRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * User management service with Just-In-Time (JIT) provisioning.
 *
 * <p>On first login (JWT authentication), creates a local user record
 * in PostgreSQL from the Keycloak JWT claims. Subsequent logins
 * update the last_login timestamp.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {

    private final UserRepository userRepository;
    private final AuditService auditService;

    /**
     * Provision or update a user based on JWT claims.
     * Called after successful authentication.
     *
     * @param jwt the validated Keycloak JWT
     * @return the user entity
     */
    public User provisionFromJwt(Jwt jwt) {
        String subject = jwt.getSubject();
        String email = jwt.getClaimAsString("email");
        String name = jwt.getClaimAsString("name");
        String displayName = name != null ? name : jwt.getClaimAsString("preferred_username");

        return userRepository.findByIdpSubject(subject)
                .map(existing -> updateLastLogin(existing))
                .orElseGet(() -> createUser(subject, email, displayName));
    }

    /**
     * Get a user by ID.
     *
     * @param userId the user ID
     * @return the user entity, or null if not found
     */
    public User getUserById(String userId) {
        return userRepository.findById(userId).orElse(null);
    }

    /**
     * Get a user by email.
     *
     * @param email the email address
     * @return the user entity, or null if not found
     */
    public User getUserByEmail(String email) {
        return userRepository.findByEmail(email).orElse(null);
    }

    // ═══════════════════════════════════════════════════════════
    // INTERNAL
    // ═══════════════════════════════════════════════════════════

    private User createUser(String idpSubject, String email, String displayName) {
        // Use email prefix as user ID if email is available
        String userId = email != null ? email.split("@")[0] : idpSubject;

        User user = User.builder()
                .userId(userId)
                .email(email != null ? email : userId + "@unknown.com")
                .displayName(displayName != null ? displayName : userId)
                .idpSubject(idpSubject)
                .lastLogin(Instant.now())
                .build();

        user = userRepository.save(user);

        auditService.logUserLogin(userId, user.getEmail());
        log.info("User JIT-provisioned: userId={}, email={}", userId, email);

        return user;
    }

    private User updateLastLogin(User user) {
        user.setLastLogin(Instant.now());
        return userRepository.save(user);
    }
}

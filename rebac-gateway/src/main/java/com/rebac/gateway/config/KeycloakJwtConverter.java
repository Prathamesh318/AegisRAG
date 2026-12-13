package com.rebac.gateway.config;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Custom JWT converter that extracts Keycloak realm and client roles
 * and maps them to Spring Security authorities.
 *
 * <p>Keycloak JWT structure:
 * <pre>
 * {
 *   "realm_access": { "roles": ["admin", "user"] },
 *   "resource_access": {
 *     "rebac-gateway": { "roles": ["manage_documents"] }
 *   }
 * }
 * </pre>
 */
@Component
public class KeycloakJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final String REALM_ACCESS_CLAIM = "realm_access";
    private static final String RESOURCE_ACCESS_CLAIM = "resource_access";
    private static final String ROLES_KEY = "roles";
    private static final String CLIENT_ID = "rebac-gateway";

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Collection<GrantedAuthority> authorities = Stream.concat(
                extractRealmRoles(jwt).stream(),
                extractClientRoles(jwt).stream()
        ).collect(Collectors.toSet());

        // Use preferred_username as principal name, fallback to sub
        String principalName = jwt.getClaimAsString("preferred_username");
        if (principalName == null || principalName.isBlank()) {
            principalName = jwt.getSubject();
        }

        return new JwtAuthenticationToken(jwt, authorities, principalName);
    }

    /**
     * Extract realm-level roles from the JWT.
     * Maps "admin" → ROLE_ADMIN, "user" → ROLE_USER, etc.
     */
    @SuppressWarnings("unchecked")
    private Collection<GrantedAuthority> extractRealmRoles(Jwt jwt) {
        Map<String, Object> realmAccess = jwt.getClaimAsMap(REALM_ACCESS_CLAIM);
        if (realmAccess == null) {
            return Collections.emptyList();
        }

        Object roles = realmAccess.get(ROLES_KEY);
        if (roles instanceof Collection<?> roleList) {
            return roleList.stream()
                    .filter(String.class::isInstance)
                    .map(role -> new SimpleGrantedAuthority("ROLE_" + ((String) role).toUpperCase()))
                    .collect(Collectors.toList());
        }

        return Collections.emptyList();
    }

    /**
     * Extract client-level roles for the "rebac-gateway" client.
     */
    @SuppressWarnings("unchecked")
    private Collection<GrantedAuthority> extractClientRoles(Jwt jwt) {
        Map<String, Object> resourceAccess = jwt.getClaimAsMap(RESOURCE_ACCESS_CLAIM);
        if (resourceAccess == null) {
            return Collections.emptyList();
        }

        Object clientAccess = resourceAccess.get(CLIENT_ID);
        if (clientAccess instanceof Map<?, ?> clientMap) {
            Object roles = ((Map<String, Object>) clientMap).get(ROLES_KEY);
            if (roles instanceof Collection<?> roleList) {
                return roleList.stream()
                        .filter(String.class::isInstance)
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + ((String) role).toUpperCase()))
                        .collect(Collectors.toList());
            }
        }

        return Collections.emptyList();
    }
}

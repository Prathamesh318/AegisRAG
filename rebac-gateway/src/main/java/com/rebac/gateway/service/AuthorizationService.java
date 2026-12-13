package com.rebac.gateway.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.rebac.gateway.client.OpenFgaClientWrapper;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Core authorization service consumed by controllers and other services.
 *
 * <p>Provides the primary authorization interface:
 * <ul>
 *   <li>{@link #getAuthorizedDocumentIds(String)} — get all document IDs a user can view (cache-first)</li>
 *   <li>{@link #canUserViewDocument(String, String)} — single document check</li>
 *   <li>{@link #grantPermission(String, String, String)} — write a tuple + audit + cache invalidation</li>
 *   <li>{@link #revokePermission(String, String, String)} — delete a tuple + audit + cache invalidation</li>
 * </ul>
 */
@Service
@Slf4j
public class AuthorizationService {

    private final OpenFgaClientWrapper openFgaClient;
    private final AuthCacheService authCacheService;
    private final AuditService auditService;

    private final Counter cacheHitCounter;
    private final Counter cacheMissCounter;

    public AuthorizationService(OpenFgaClientWrapper openFgaClient,
                                AuthCacheService authCacheService,
                                AuditService auditService,
                                MeterRegistry meterRegistry) {
        this.openFgaClient = openFgaClient;
        this.authCacheService = authCacheService;
        this.auditService = auditService;

        this.cacheHitCounter = Counter.builder("rebac.auth.cache.hits")
                .description("Number of auth cache hits")
                .register(meterRegistry);
        this.cacheMissCounter = Counter.builder("rebac.auth.cache.misses")
                .description("Number of auth cache misses")
                .register(meterRegistry);
    }

    // ═══════════════════════════════════════════════════════════
    // PRIMARY AUTHORIZATION METHODS
    // ═══════════════════════════════════════════════════════════

    /**
     * Get all document IDs that a user is authorized to view.
     *
     * <p>Flow: Redis cache → OpenFGA ListObjects → cache result.
     *
     * @param userId the user ID (e.g. "alice")
     * @return set of document IDs the user can view
     */
    @Timed(value = "rebac.auth.check.duration", description = "Authorization check duration")
    public Set<String> getAuthorizedDocumentIds(String userId) {
        // 1. Check cache
        Set<String> cached = authCacheService.getCachedAuthorizedDocIds(userId);
        if (cached != null) {
            cacheHitCounter.increment();
            return cached;
        }
        cacheMissCounter.increment();

        // 2. Query OpenFGA
        String fgaUser = "user:" + userId;
        List<String> objectIds = openFgaClient.listObjects(fgaUser, "can_view", "document");

        // 3. Extract document IDs (strip "document:" prefix)
        Set<String> docIds = objectIds.stream()
                .map(id -> id.startsWith("document:") ? id.substring("document:".length()) : id)
                .collect(Collectors.toCollection(HashSet::new));

        // 4. Cache the result
        authCacheService.cacheAuthorizedDocIds(userId, docIds);

        log.info("Authorization resolved for user={}: {} documents accessible", userId, docIds.size());

        // 5. Audit
        auditService.logAuthCheck(userId, "list_objects", "document", "ALLOW",
                "Resolved " + docIds.size() + " authorized documents");

        return docIds;
    }

    /**
     * Check if a user can view a specific document.
     *
     * @param userId     the user ID
     * @param documentId the document ID
     * @return true if the user can view the document
     */
    @Timed(value = "rebac.auth.check.duration", description = "Single document auth check")
    public boolean canUserViewDocument(String userId, String documentId) {
        // Try cache first
        Set<String> cached = authCacheService.getCachedAuthorizedDocIds(userId);
        if (cached != null) {
            cacheHitCounter.increment();
            boolean allowed = cached.contains(documentId);
            auditService.logAuthCheck(userId, "can_view", "document:" + documentId,
                    allowed ? "ALLOW" : "DENY", "cache_hit");
            return allowed;
        }
        cacheMissCounter.increment();

        // Direct OpenFGA check
        String fgaUser = "user:" + userId;
        String fgaObject = "document:" + documentId;
        boolean allowed = openFgaClient.check(fgaUser, "can_view", fgaObject);

        auditService.logAuthCheck(userId, "can_view", fgaObject,
                allowed ? "ALLOW" : "DENY", "direct_check");

        return allowed;
    }

    // ═══════════════════════════════════════════════════════════
    // PERMISSION MUTATION
    // ═══════════════════════════════════════════════════════════

    /**
     * Grant a permission (write a relationship tuple).
     * Invalidates the auth cache for the affected user.
     *
     * @param subject  e.g. "user:alice" or "group:engineering#member"
     * @param relation e.g. "viewer", "editor", "owner"
     * @param object   e.g. "document:doc123"
     */
    public void grantPermission(String subject, String relation, String object) {
        openFgaClient.writeTuple(subject, relation, object);

        // Invalidate cache for the affected user
        String userId = extractUserId(subject);
        if (userId != null) {
            authCacheService.invalidateUser(userId);
        }

        auditService.logPermissionChange(
                extractActorId(subject), "GRANT",
                relation, object, "Permission granted: " + subject + "#" + relation + "@" + object);

        log.info("Permission GRANTED: {}#{}@{}", subject, relation, object);
    }

    /**
     * Revoke a permission (delete a relationship tuple).
     * Invalidates the auth cache for the affected user.
     *
     * @param subject  e.g. "user:alice"
     * @param relation e.g. "viewer"
     * @param object   e.g. "document:doc123"
     */
    public void revokePermission(String subject, String relation, String object) {
        openFgaClient.deleteTuple(subject, relation, object);

        // Invalidate cache for the affected user
        String userId = extractUserId(subject);
        if (userId != null) {
            authCacheService.invalidateUser(userId);
        }

        auditService.logPermissionChange(
                extractActorId(subject), "REVOKE",
                relation, object, "Permission revoked: " + subject + "#" + relation + "@" + object);

        log.info("Permission REVOKED: {}#{}@{}", subject, relation, object);
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    /**
     * Extract the user ID from a subject string.
     * e.g. "user:alice" → "alice", "group:eng#member" → null
     */
    private String extractUserId(String subject) {
        if (subject != null && subject.startsWith("user:")) {
            return subject.substring("user:".length());
        }
        return null;
    }

    private String extractActorId(String subject) {
        if (subject != null && subject.contains(":")) {
            return subject.substring(subject.indexOf(':') + 1);
        }
        return subject;
    }
}

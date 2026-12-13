package com.rebac.gateway.service;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rebac.gateway.client.OpenFgaClientWrapper;
import com.rebac.gateway.model.DocumentPermission;
import com.rebac.gateway.repository.DocumentPermissionRepository;

import dev.openfga.sdk.api.client.model.ClientTupleKey;
import dev.openfga.sdk.api.client.model.ClientTupleKeyWithoutCondition;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Service for managing relationship tuples in OpenFGA and persisting
 * permission records in PostgreSQL for audit/admin visibility.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TupleManagerService {

    private final OpenFgaClientWrapper openFgaClient;
    private final AuthCacheService authCacheService;
    private final AuditService auditService;

    /**
     * Write a relationship tuple to OpenFGA and persist to PostgreSQL.
     *
     * @param subjectType e.g. "user", "group"
     * @param subjectId   e.g. "alice", "engineering"
     * @param relation    e.g. "viewer", "editor", "owner"
     * @param objectType  e.g. "document", "folder"
     * @param objectId    e.g. "doc123", "finance-docs"
     */
    public void writeRelationship(String subjectType, String subjectId,
                                  String relation, String objectType, String objectId) {
        // Build OpenFGA subject string
        String fgaSubject = buildSubject(subjectType, subjectId);
        String fgaObject = objectType + ":" + objectId;

        // Write to OpenFGA
        openFgaClient.writeTuple(fgaSubject, relation, fgaObject);

        // Invalidate cache if it's a user
        if ("user".equals(subjectType)) {
            authCacheService.invalidateUser(subjectId);
        }

        // Audit
        auditService.logPermissionChange(subjectId, "GRANT", relation, fgaObject,
                "Tuple written: " + fgaSubject + "#" + relation + "@" + fgaObject);

        log.info("Relationship written: {}#{}@{}", fgaSubject, relation, fgaObject);
    }

    /**
     * Delete a relationship tuple from OpenFGA.
     */
    public void deleteRelationship(String subjectType, String subjectId,
                                   String relation, String objectType, String objectId) {
        String fgaSubject = buildSubject(subjectType, subjectId);
        String fgaObject = objectType + ":" + objectId;

        openFgaClient.deleteTuple(fgaSubject, relation, fgaObject);

        if ("user".equals(subjectType)) {
            authCacheService.invalidateUser(subjectId);
        }

        auditService.logPermissionChange(subjectId, "REVOKE", relation, fgaObject,
                "Tuple deleted: " + fgaSubject + "#" + relation + "@" + fgaObject);

        log.info("Relationship deleted: {}#{}@{}", fgaSubject, relation, fgaObject);
    }

    /**
     * Batch-write multiple tuples (e.g., during document ingestion).
     */
    public void batchWriteRelationships(List<TupleEntry> entries) {
        List<ClientTupleKey> tuples = entries.stream()
                .map(e -> new ClientTupleKey()
                        .user(buildSubject(e.subjectType(), e.subjectId()))
                        .relation(e.relation())
                        ._object(e.objectType() + ":" + e.objectId()))
                .toList();

        openFgaClient.writeTuples(tuples);

        // Invalidate caches for all affected users
        entries.stream()
                .filter(e -> "user".equals(e.subjectType()))
                .map(TupleEntry::subjectId)
                .distinct()
                .forEach(authCacheService::invalidateUser);

        log.info("Batch wrote {} relationship tuples", entries.size());
    }

    /**
     * Check if a specific relationship exists.
     */
    public boolean checkRelationship(String subjectType, String subjectId,
                                     String relation, String objectType, String objectId) {
        String fgaSubject = buildSubject(subjectType, subjectId);
        String fgaObject = objectType + ":" + objectId;
        return openFgaClient.check(fgaSubject, relation, fgaObject);
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    private String buildSubject(String subjectType, String subjectId) {
        if ("group".equals(subjectType)) {
            return "group:" + subjectId + "#member";
        }
        return subjectType + ":" + subjectId;
    }

    /**
     * Record representing a single tuple entry for batch operations.
     */
    public record TupleEntry(
            String subjectType,
            String subjectId,
            String relation,
            String objectType,
            String objectId
    ) {}
}

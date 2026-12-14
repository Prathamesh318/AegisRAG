package com.rebac.gateway.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.rebac.gateway.client.OpenFgaClientWrapper;
import com.rebac.gateway.dto.PermissionDTO;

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

        // Invalidate cache for affected user(s), group members, or folder subscribers
        invalidateSubjectCache(subjectType, subjectId, objectType);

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

        invalidateSubjectCache(subjectType, subjectId, objectType);

        auditService.logPermissionChange(subjectId, "REVOKE", relation, fgaObject,
                "Tuple deleted: " + fgaSubject + "#" + relation + "@" + fgaObject);

        log.info("Relationship deleted: {}#{}@{}", fgaSubject, relation, fgaObject);
    }

    /**
     * List all OpenFGA relationship tuples attached directly to an object.
     */
    public List<PermissionDTO.PermissionEntry> listObjectPermissions(String objectType, String objectId) {
        String fgaObject = objectType + ":" + objectId;
        return openFgaClient.readTuplesForObject(fgaObject).stream()
                .map(t -> {
                    String rawUser = t.user();
                    String subjType = "user";
                    String subjId = rawUser;
                    if (rawUser.contains(":")) {
                        int idx = rawUser.indexOf(':');
                        subjType = rawUser.substring(0, idx);
                        subjId = rawUser.substring(idx + 1);
                        if (subjId.contains("#")) {
                            subjId = subjId.substring(0, subjId.indexOf('#'));
                        }
                    }
                    return PermissionDTO.PermissionEntry.builder()
                            .subjectType(subjType)
                            .subjectId(subjId)
                            .relation(t.relation())
                            .source("OPENFGA")
                            .syncedAt(t.timestamp())
                            .build();
                })
                .toList();
    }

    /**
     * Delete every OpenFGA tuple referencing the given object (e.g. on document deletion).
     */
    public int deleteAllObjectRelationships(String objectType, String objectId) {
        int deleted = openFgaClient.deleteAllTuplesForObject(objectType + ":" + objectId);
        if (deleted > 0) {
            authCacheService.invalidateAll();
        }
        return deleted;
    }

    /**
     * Invalidate Redis auth caches for a user, all members of a group (including nested groups),
     * or all users when folder hierarchy tuples change.
     */
    public void invalidateSubjectCache(String subjectType, String subjectId, String objectType) {
        if ("folder".equalsIgnoreCase(objectType) || "folder".equalsIgnoreCase(subjectType)) {
            authCacheService.invalidateAll();
            return;
        }
        if ("user".equalsIgnoreCase(subjectType)) {
            authCacheService.invalidateUser(subjectId);
            return;
        }
        if ("group".equalsIgnoreCase(subjectType)) {
            Set<String> members = new HashSet<>();
            collectGroupMembers(subjectId, members, new HashSet<>());
            if (!members.isEmpty()) {
                authCacheService.invalidateUsers(members);
            } else {
                authCacheService.invalidateAll();
            }
        }
    }

    private void collectGroupMembers(String groupId, Set<String> outUsers, Set<String> visitedGroups) {
        if (!visitedGroups.add(groupId)) return;
        for (var tuple : openFgaClient.readTuplesForObject("group:" + groupId)) {
            String subject = tuple.user();
            if (subject.startsWith("user:")) {
                outUsers.add(subject.substring("user:".length()));
            } else if (subject.startsWith("group:")) {
                String nested = subject.substring("group:".length());
                if (nested.contains("#")) {
                    nested = nested.substring(0, nested.indexOf('#'));
                }
                collectGroupMembers(nested, outUsers, visitedGroups);
            }
        }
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

package com.rebac.gateway.service;

import java.time.Instant;
import java.util.Map;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rebac.gateway.model.AuditEvent;
import com.rebac.gateway.model.AuditEvent.*;
import com.rebac.gateway.repository.AuditEventRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Append-only audit event service for compliance and security monitoring.
 *
 * <p>All audit events are persisted to PostgreSQL. The audit_events table
 * is protected by database triggers that prevent UPDATE and DELETE operations.
 *
 * <p>Write operations are async to avoid blocking the request hot path.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuditService {

    private final AuditEventRepository auditEventRepository;
    private final ObjectMapper objectMapper;

    // ═══════════════════════════════════════════════════════════
    // AUDIT LOGGING METHODS
    // ═══════════════════════════════════════════════════════════

    /**
     * Log a generic audit event.
     */
    @Async
    public void log(EventType eventType, String actorId, ActorType actorType,
                    String resourceType, String resourceId, String action,
                    Decision decision, String reason, Map<String, Object> context) {
        try {
            AuditEvent event = AuditEvent.builder()
                    .eventType(eventType)
                    .actorId(actorId)
                    .actorType(actorType)
                    .resourceType(resourceType)
                    .resourceId(resourceId)
                    .action(action)
                    .decision(decision)
                    .reason(reason)
                    .context(serializeContext(context))
                    .timestamp(Instant.now())
                    .build();

            auditEventRepository.save(event);
            log.debug("Audit event logged: type={}, actor={}, action={}", eventType, actorId, action);
        } catch (Exception e) {
            // Audit failures should not break the main flow
            log.error("Failed to log audit event: type={}, actor={}, action={}",
                    eventType, actorId, action, e);
        }
    }

    // ═══════════════════════════════════════════════════════════
    // CONVENIENCE METHODS
    // ═══════════════════════════════════════════════════════════

    /**
     * Log an authorization check event.
     */
    public void logAuthCheck(String userId, String action, String resource,
                             String decision, String reason) {
        log(EventType.AUTH_CHECK, userId, ActorType.USER,
                "document", resource, action,
                "ALLOW".equals(decision) ? Decision.ALLOW : Decision.DENY,
                reason, null);
    }

    /**
     * Log a permission change event (grant or revoke).
     */
    public void logPermissionChange(String actorId, String action,
                                    String relation, String object, String reason) {
        EventType eventType = "GRANT".equals(action)
                ? EventType.PERMISSION_GRANT
                : EventType.PERMISSION_REVOKE;

        log(eventType, actorId, ActorType.USER,
                extractObjectType(object), extractObjectId(object),
                action + ":" + relation,
                null, reason, Map.of("relation", relation, "object", object));
    }

    /**
     * Log a query event.
     */
    public void logQueryEvent(String userId, String query, String traceId,
                              double latencyMs, int authorizedDocCount) {
        log(EventType.QUERY, userId, ActorType.USER,
                "query", traceId, "execute_query",
                Decision.ALLOW, null,
                Map.of(
                        "query_length", query.length(),
                        "latency_ms", latencyMs,
                        "authorized_doc_count", authorizedDocCount
                ));
    }

    /**
     * Log a user login event.
     */
    public void logUserLogin(String userId, String email) {
        log(EventType.USER_LOGIN, userId, ActorType.USER,
                "user", userId, "login",
                Decision.ALLOW, null, Map.of("email", email));
    }

    /**
     * Log an ingestion event.
     */
    public void logIngestionEvent(String actorId, String documentId,
                                  String action, String status) {
        log(EventType.INGESTION, actorId, ActorType.SERVICE,
                "document", documentId, action,
                null, status, null);
    }

    /**
     * Log an admin action.
     */
    public void logAdminAction(String adminId, String resourceType,
                               String resourceId, String action, String details) {
        log(EventType.ADMIN_ACTION, adminId, ActorType.USER,
                resourceType, resourceId, action,
                null, details, null);
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    private String serializeContext(Map<String, Object> context) {
        if (context == null) return null;
        try {
            return objectMapper.writeValueAsString(context);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize audit context: {}", e.getMessage());
            return "{}";
        }
    }

    private String extractObjectType(String object) {
        if (object != null && object.contains(":")) {
            return object.substring(0, object.indexOf(':'));
        }
        return "unknown";
    }

    private String extractObjectId(String object) {
        if (object != null && object.contains(":")) {
            return object.substring(object.indexOf(':') + 1);
        }
        return object;
    }
}

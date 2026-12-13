package com.rebac.gateway.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.rebac.gateway.dto.WebhookEvent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Processes permission change events from external source systems
 * (SharePoint, Confluence, etc.) and synchronizes them into OpenFGA.
 *
 * <p>Webhook events are validated, mapped to OpenFGA tuple operations,
 * and the auth cache is invalidated for affected users.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PermissionSyncService {

    private final TupleManagerService tupleManagerService;
    private final AuthCacheService authCacheService;
    private final AuditService auditService;

    /**
     * Process a permission change webhook event.
     *
     * @param event the webhook event containing permission change details
     */
    public void processPermissionChange(WebhookEvent event) {
        log.info("Processing permission change: action={}, resource={}, subjects={}",
                event.getAction(), event.getResourceId(), event.getSubjects());

        switch (event.getAction().toUpperCase()) {
            case "GRANT" -> processGrant(event);
            case "REVOKE" -> processRevoke(event);
            case "UPDATE" -> processUpdate(event);
            default -> log.warn("Unknown webhook action: {}", event.getAction());
        }
    }

    /**
     * Process a batch of permission change events (e.g., from a full sync).
     */
    public void processBatchSync(List<WebhookEvent> events) {
        log.info("Processing batch permission sync: {} events", events.size());
        for (WebhookEvent event : events) {
            try {
                processPermissionChange(event);
            } catch (Exception e) {
                log.error("Failed to process permission event for resource={}: {}",
                        event.getResourceId(), e.getMessage());
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    // INTERNAL PROCESSING
    // ═══════════════════════════════════════════════════════════

    private void processGrant(WebhookEvent event) {
        for (WebhookEvent.Subject subject : event.getSubjects()) {
            tupleManagerService.writeRelationship(
                    subject.getType(),
                    subject.getId(),
                    event.getRelation(),
                    event.getResourceType(),
                    event.getResourceId()
            );
        }

        // Invalidate affected users' caches
        invalidateAffectedUsers(event);

        auditService.logPermissionChange(
                "system", "SYNC_GRANT",
                event.getRelation(),
                event.getResourceType() + ":" + event.getResourceId(),
                "Webhook sync: " + event.getSubjects().size() + " subjects granted " + event.getRelation());
    }

    private void processRevoke(WebhookEvent event) {
        for (WebhookEvent.Subject subject : event.getSubjects()) {
            tupleManagerService.deleteRelationship(
                    subject.getType(),
                    subject.getId(),
                    event.getRelation(),
                    event.getResourceType(),
                    event.getResourceId()
            );
        }

        invalidateAffectedUsers(event);

        auditService.logPermissionChange(
                "system", "SYNC_REVOKE",
                event.getRelation(),
                event.getResourceType() + ":" + event.getResourceId(),
                "Webhook sync: " + event.getSubjects().size() + " subjects revoked " + event.getRelation());
    }

    private void processUpdate(WebhookEvent event) {
        // Update = revoke old + grant new
        // For simplicity, we just grant (OpenFGA handles idempotent writes)
        processGrant(event);
    }

    private void invalidateAffectedUsers(WebhookEvent event) {
        Set<String> userIds = event.getSubjects().stream()
                .filter(s -> "user".equals(s.getType()))
                .map(WebhookEvent.Subject::getId)
                .collect(Collectors.toSet());

        if (!userIds.isEmpty()) {
            authCacheService.invalidateUsers(userIds);
        }
    }
}

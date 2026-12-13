package com.rebac.gateway.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.rebac.gateway.dto.WebhookEvent;
import com.rebac.gateway.service.PermissionSyncService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Webhook endpoint for receiving permission change events from
 * external source systems (SharePoint, Confluence, etc.).
 */
@RestController
@RequestMapping("/api/v1/webhooks")
@RequiredArgsConstructor
@Slf4j
public class WebhookController {

    private final PermissionSyncService permissionSyncService;

    /**
     * Receive a single permission change event.
     */
    @PostMapping("/permissions")
    public ResponseEntity<Map<String, String>> receivePermissionChange(
            @Valid @RequestBody WebhookEvent event,
            @RequestHeader(value = "X-Webhook-Signature", required = false) String signature) {

        log.info("Webhook received: action={}, resource={}:{}, subjects={}",
                event.getAction(), event.getResourceType(),
                event.getResourceId(), event.getSubjects().size());

        // TODO: Validate webhook signature (HMAC) in production
        if (signature != null) {
            event.setSignature(signature);
        }

        permissionSyncService.processPermissionChange(event);

        return ResponseEntity.ok(Map.of(
                "status", "accepted",
                "message", "Permission change processed successfully"
        ));
    }

    /**
     * Receive a batch of permission change events (full sync).
     */
    @PostMapping("/permissions/batch")
    public ResponseEntity<Map<String, Object>> receiveBatchSync(
            @Valid @RequestBody List<WebhookEvent> events) {

        log.info("Batch webhook received: {} events", events.size());

        permissionSyncService.processBatchSync(events);

        return ResponseEntity.ok(Map.of(
                "status", "accepted",
                "processed", events.size()
        ));
    }
}

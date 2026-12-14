package com.rebac.gateway.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rebac.gateway.dto.WebhookEvent;
import com.rebac.gateway.exception.UnauthorizedException;
import com.rebac.gateway.service.PermissionSyncService;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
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
    private final ObjectMapper objectMapper;
    private final Validator validator;

    @Value("${app.webhook.secret:}")
    private String webhookSecret;

    /**
     * Receive a single permission change event.
     */
    @PostMapping("/permissions")
    public ResponseEntity<Map<String, String>> receivePermissionChange(
            @RequestBody byte[] rawBody,
            @RequestHeader(value = "X-Webhook-Signature", required = false) String signature) throws Exception {

        verifySignature(rawBody, signature);

        WebhookEvent event = objectMapper.readValue(rawBody, WebhookEvent.class);
        validatePayload(event);

        log.info("Webhook received: action={}, resource={}:{}, subjects={}",
                event.getAction(), event.getResourceType(),
                event.getResourceId(), event.getSubjects().size());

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
            @RequestBody byte[] rawBody,
            @RequestHeader(value = "X-Webhook-Signature", required = false) String signature) throws Exception {

        verifySignature(rawBody, signature);

        List<WebhookEvent> events = objectMapper.readValue(rawBody, new TypeReference<>() {});
        for (WebhookEvent event : events) {
            validatePayload(event);
        }

        log.info("Batch webhook received: {} events", events.size());

        permissionSyncService.processBatchSync(events);

        return ResponseEntity.ok(Map.of(
                "status", "accepted",
                "processed", events.size()
        ));
    }

    private void verifySignature(byte[] rawBody, String signature) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return;
        }
        if (signature == null || signature.isBlank()) {
            throw new UnauthorizedException("Missing X-Webhook-Signature header");
        }
        String provided = signature.startsWith("sha256=")
                ? signature.substring("sha256=".length())
                : signature;

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(rawBody));

            boolean valid = MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    provided.toLowerCase().getBytes(StandardCharsets.UTF_8));
            if (!valid) {
                throw new UnauthorizedException("Invalid X-Webhook-Signature");
            }
        } catch (UnauthorizedException e) {
            throw e;
        } catch (Exception e) {
            throw new UnauthorizedException("Failed to verify webhook signature");
        }
    }

    private void validatePayload(WebhookEvent event) {
        Set<ConstraintViolation<WebhookEvent>> violations = validator.validate(event);
        if (!violations.isEmpty()) {
            String msg = violations.stream()
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("Invalid webhook payload");
            throw new IllegalArgumentException(msg);
        }
    }
}

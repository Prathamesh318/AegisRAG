package com.rebac.gateway.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rebac.gateway.client.OpenFgaClientWrapper;
import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.config.RabbitConfig;
import com.rebac.gateway.dto.PermissionDTO;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.AuditEvent;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.model.Group;
import com.rebac.gateway.model.QueryTrace;
import com.rebac.gateway.model.UserGroupMembership;
import com.rebac.gateway.repository.AuditEventRepository;
import com.rebac.gateway.repository.DocumentPermissionRepository;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.repository.GroupRepository;
import com.rebac.gateway.repository.QueryTraceRepository;
import com.rebac.gateway.repository.UserRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.MinioStorageService;
import com.rebac.gateway.service.TupleManagerService;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Admin endpoints for ingestion (with MinIO blob storage), document purge,
 * audit trail, OpenFGA Explain Access, group management, folder ReBAC, and analytics.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Slf4j
public class AdminController {

    private static final List<String> DEFAULT_GROUPS =
            List.of("engineering", "finance", "exec", "leadership", "hr");
    private static final List<String> DEFAULT_FOLDERS =
            List.of("engineering-docs", "finance-docs", "api-specs");

    private final DocumentRepository documentRepository;
    private final DocumentPermissionRepository documentPermissionRepository;
    private final AuditEventRepository auditEventRepository;
    private final GroupRepository groupRepository;
    private final UserRepository userRepository;
    private final QueryTraceRepository queryTraceRepository;
    private final OpenFgaClientWrapper openFgaClient;
    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final AuditService auditService;
    private final RagEngineClient ragEngineClient;
    private final TupleManagerService tupleManagerService;
    private final MinioStorageService minioStorageService;
    private final ObjectMapper objectMapper;

    @PostMapping("/ingest")
    @Operation(summary = "Ingest a document via JSON metadata and optional inline text content (Admin only)")
    public ResponseEntity<Map<String, String>> triggerIngestion(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody IngestRequest request) {

        String userId = jwt.getSubject();
        String documentId = UUID.randomUUID().toString();
        String filePath = (request.filePath() != null && !request.filePath().isBlank())
                ? request.filePath()
                : "/data/documents/" + documentId + ".txt";

        String objectKey = null;
        if (request.content() != null && !request.content().isBlank()) {
            String candidateKey = documentId + "/" + sanitizeFilename(request.title()) + ".txt";
            if (minioStorageService.putObject(
                    candidateKey,
                    request.content().getBytes(StandardCharsets.UTF_8),
                    request.mimeType() != null && !request.mimeType().isBlank() ? request.mimeType() : "text/plain")) {
                objectKey = candidateKey;
                filePath = "minio://" + minioStorageService.getBucket() + "/" + objectKey;
            }
        }

        Document document = Document.builder()
                .documentId(documentId)
                .title(request.title())
                .filePath(filePath)
                .mimeType(request.mimeType())
                .ingestionStatus(Document.IngestionStatus.PENDING)
                .build();

        documentRepository.save(document);

        Map<String, String> message = new HashMap<>();
        message.put("document_id", documentId);
        message.put("title", request.title());
        message.put("file_path", filePath);
        message.put("mime_type", request.mimeType() != null ? request.mimeType() : "");
        message.put("source_id", request.sourceId() != null ? request.sourceId() : "");
        if (objectKey != null) {
            message.put("minio_bucket", minioStorageService.getBucket());
            message.put("minio_object_key", objectKey);
        }
        if (request.content() != null && !request.content().isBlank()) {
            message.put("content", request.content());
        }

        rabbitTemplate.convertAndSend(
                RabbitConfig.INGESTION_EXCHANGE,
                RabbitConfig.INGESTION_ROUTING_KEY,
                message
        );

        auditService.logIngestionEvent(userId, documentId, "ingest_triggered", "PENDING");
        log.info("Ingestion triggered by {}: documentId={}, title={}", userId, documentId, request.title());

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "documentId", documentId,
                "status", "PENDING",
                "message", "Document ingestion queued"
        ));
    }

    @PostMapping(value = "/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a file (.txt, .md, .pdf, .docx), store in MinIO, and queue indexing (Admin only)")
    public ResponseEntity<Map<String, String>> uploadDocument(
            @AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "sourceId", required = false) String sourceId) throws IOException {

        String userId = jwt.getSubject();
        String documentId = UUID.randomUUID().toString();
        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : documentId + ".txt";
        String resolvedTitle = (title != null && !title.isBlank()) ? title : originalName;
        String mimeType = file.getContentType() != null ? file.getContentType() : "text/plain";
        byte[] bytes = file.getBytes();

        String objectKey = documentId + "/" + originalName.replaceAll("[\\\\/]+", "_");
        boolean storedInMinio = minioStorageService.putObject(objectKey, bytes, mimeType);
        String storedPath = storedInMinio
                ? "minio://" + minioStorageService.getBucket() + "/" + objectKey
                : "/uploads/" + originalName;

        Document document = Document.builder()
                .documentId(documentId)
                .title(resolvedTitle)
                .filePath(storedPath)
                .mimeType(mimeType)
                .ingestionStatus(Document.IngestionStatus.PENDING)
                .build();

        documentRepository.save(document);

        Map<String, String> message = new HashMap<>();
        message.put("document_id", documentId);
        message.put("title", resolvedTitle);
        message.put("file_path", originalName);
        message.put("mime_type", mimeType);
        message.put("source_id", sourceId != null ? sourceId : "");
        if (storedInMinio) {
            message.put("minio_bucket", minioStorageService.getBucket());
            message.put("minio_object_key", objectKey);
        } else {
            message.put("content_base64", Base64.getEncoder().encodeToString(bytes));
        }

        rabbitTemplate.convertAndSend(
                RabbitConfig.INGESTION_EXCHANGE,
                RabbitConfig.INGESTION_ROUTING_KEY,
                message
        );

        auditService.logIngestionEvent(userId, documentId, "upload_triggered", "PENDING");
        log.info("File upload queued by {}: documentId={}, filename={}, minio={}",
                userId, documentId, originalName, storedInMinio);

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "documentId", documentId,
                "title", resolvedTitle,
                "status", "PENDING",
                "message", storedInMinio
                        ? "File stored in MinIO and queued for indexing"
                        : "File uploaded and queued for indexing"
        ));
    }

    @GetMapping("/documents/{documentId}/status")
    public ResponseEntity<Map<String, String>> getIngestionStatus(@PathVariable String documentId) {
        return documentRepository.findById(documentId)
                .map(doc -> {
                    Map<String, String> body = new LinkedHashMap<>();
                    body.put("documentId", doc.getDocumentId());
                    body.put("title", doc.getTitle());
                    body.put("status", doc.getIngestionStatus().name());
                    body.put("chunkCount", String.valueOf(doc.getChunkCount()));
                    body.put("retryCount", String.valueOf(doc.getRetryCount() != null ? doc.getRetryCount() : 0));
                    if (doc.getLastError() != null) {
                        body.put("errorMessage", doc.getLastError());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    // ═══════════════════════════════════════════════════════════
    // DLQ & FAILED INGESTION MANAGEMENT
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/documents/failed")
    @Operation(summary = "List documents in ERROR state along with RabbitMQ DLQ message count (Admin only)")
    public ResponseEntity<Map<String, Object>> listFailedIngestions() {
        List<Map<String, Object>> failed = documentRepository
                .findByIngestionStatus(Document.IngestionStatus.ERROR).stream()
                .sorted(Comparator.comparing(Document::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(doc -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("documentId", doc.getDocumentId());
                    row.put("title", doc.getTitle());
                    row.put("filePath", doc.getFilePath());
                    row.put("mimeType", doc.getMimeType());
                    row.put("lastError", doc.getLastError());
                    row.put("retryCount", doc.getRetryCount() != null ? doc.getRetryCount() : 0);
                    row.put("createdAt", doc.getCreatedAt() != null ? doc.getCreatedAt().toString() : null);
                    return row;
                })
                .toList();

        return ResponseEntity.ok(Map.of(
                "dlqQueue", RabbitConfig.INGESTION_DLQ,
                "dlqMessageCount", getDlqMessageCount(),
                "failedDocuments", failed
        ));
    }

    @PostMapping("/documents/{documentId}/retry")
    @Transactional
    @Operation(summary = "Retry ingestion for a failed document and drain matching DLQ message (Admin only)")
    public ResponseEntity<Map<String, Object>> retryFailedDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId,
            @RequestBody(required = false) RetryOverrideRequest override) {

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        Map<String, Object> dlqPayload = popMatchingDlqPayload(documentId);
        Map<String, Object> message = dlqPayload != null
                ? new HashMap<>(dlqPayload)
                : buildIngestionMessageFromDocument(doc);

        if (override != null && override.content() != null && !override.content().isBlank()) {
            message.put("content", override.content());
        }

        doc.setIngestionStatus(Document.IngestionStatus.PENDING);
        doc.setLastError(null);
        doc.setRetryCount(0);
        documentRepository.save(doc);

        publishForRetry(message);

        auditService.logAdminAction(jwt.getSubject(), "document", documentId,
                "retry_ingestion", "Re-queued failed document '" + doc.getTitle() + "'");

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "documentId", documentId,
                "status", "PENDING",
                "replayedFromDlq", dlqPayload != null
        ));
    }

    @PostMapping("/dlq/replay-all")
    @Transactional
    @Operation(summary = "Replay all queued messages from ingestion.documents.dlq back to ingestion.exchange (Admin only)")
    public ResponseEntity<Map<String, Object>> replayAllDlq(@AuthenticationPrincipal Jwt jwt) {
        int replayed = 0;
        for (int i = 0; i < 500; i++) {
            Object raw = rabbitTemplate.receiveAndConvert(RabbitConfig.INGESTION_DLQ);
            if (raw == null) break;
            if (raw instanceof Map<?, ?> map) {
                Map<String, Object> payload = new HashMap<>();
                map.forEach((k, v) -> payload.put(String.valueOf(k), v));
                Object docIdObj = payload.get("document_id");
                if (docIdObj != null) {
                    documentRepository.findById(String.valueOf(docIdObj)).ifPresent(doc -> {
                        doc.setIngestionStatus(Document.IngestionStatus.PENDING);
                        doc.setLastError(null);
                        doc.setRetryCount(0);
                        documentRepository.save(doc);
                    });
                }
                publishForRetry(payload);
                replayed++;
            }
        }

        auditService.logAdminAction(jwt.getSubject(), "dlq", RabbitConfig.INGESTION_DLQ,
                "replay_all_dlq", "Replayed " + replayed + " DLQ message(s)");

        return ResponseEntity.ok(Map.of(
                "replayedCount", replayed,
                "remainingDlqCount", getDlqMessageCount()
        ));
    }

    @DeleteMapping("/dlq")
    @Operation(summary = "Purge all messages from ingestion.documents.dlq (Admin only)")
    public ResponseEntity<Map<String, Object>> purgeDlq(@AuthenticationPrincipal Jwt jwt) {
        int before = getDlqMessageCount();
        amqpAdmin.purgeQueue(RabbitConfig.INGESTION_DLQ, false);
        auditService.logAdminAction(jwt.getSubject(), "dlq", RabbitConfig.INGESTION_DLQ,
                "purge_dlq", "Purged DLQ (previous count=" + before + ")");
        return ResponseEntity.ok(Map.of(
                "dlqQueue", RabbitConfig.INGESTION_DLQ,
                "purgedCount", before,
                "remainingDlqCount", getDlqMessageCount()
        ));
    }

    private int getDlqMessageCount() {
        try {
            QueueInformation info = amqpAdmin.getQueueInfo(RabbitConfig.INGESTION_DLQ);
            return info != null ? info.getMessageCount() : 0;
        } catch (Exception e) {
            log.warn("Unable to inspect DLQ queue info: {}", e.getMessage());
            return 0;
        }
    }

    private Map<String, Object> popMatchingDlqPayload(String documentId) {
        List<Map<String, Object>> nonMatching = new ArrayList<>();
        Map<String, Object> matched = null;

        for (int i = 0; i < 200; i++) {
            Object raw = rabbitTemplate.receiveAndConvert(RabbitConfig.INGESTION_DLQ);
            if (raw == null) break;
            if (raw instanceof Map<?, ?> map) {
                Map<String, Object> entry = new HashMap<>();
                map.forEach((k, v) -> entry.put(String.valueOf(k), v));
                if (matched == null && documentId.equals(String.valueOf(entry.get("document_id")))) {
                    matched = entry;
                } else {
                    nonMatching.add(entry);
                }
            }
        }

        for (Map<String, Object> other : nonMatching) {
            rabbitTemplate.convertAndSend("", RabbitConfig.INGESTION_DLQ, other);
        }
        return matched;
    }

    private Map<String, Object> buildIngestionMessageFromDocument(Document doc) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("document_id", doc.getDocumentId());
        msg.put("title", doc.getTitle());
        msg.put("file_path", doc.getFilePath() != null ? doc.getFilePath() : "");
        msg.put("mime_type", doc.getMimeType() != null ? doc.getMimeType() : "");
        msg.put("source_id", doc.getDataSource() != null ? doc.getDataSource().getSourceId() : "");
        if (doc.getFilePath() != null && doc.getFilePath().startsWith("minio://")) {
            String rest = doc.getFilePath().substring("minio://".length());
            int slash = rest.indexOf('/');
            if (slash > 0) {
                msg.put("minio_bucket", rest.substring(0, slash));
                msg.put("minio_object_key", rest.substring(slash + 1));
            }
        }
        return msg;
    }

    private void publishForRetry(Map<String, Object> message) {
        rabbitTemplate.convertAndSend(
                RabbitConfig.INGESTION_EXCHANGE,
                RabbitConfig.INGESTION_ROUTING_KEY,
                message,
                m -> {
                    m.getMessageProperties().setHeader("x-retry-count", 0);
                    return m;
                }
        );
    }

    @DeleteMapping("/documents/{documentId}")
    @Transactional
    @Operation(summary = "Delete a document from MinIO, all retrieval stores, OpenFGA, and PostgreSQL (Admin only)")
    public ResponseEntity<Map<String, Object>> deleteDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId) {

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        if (doc.getFilePath() != null && doc.getFilePath().startsWith("minio://")) {
            String rest = doc.getFilePath().substring("minio://".length());
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                minioStorageService.deleteObject(rest.substring(slash + 1));
            }
        }

        try {
            ragEngineClient.deleteDocument(documentId);
        } catch (Exception e) {
            log.warn("rag-engine purge warning for documentId={}: {}", documentId, e.getMessage());
        }

        int tuplesDeleted = tupleManagerService.deleteAllObjectRelationships("document", documentId);
        documentPermissionRepository.deleteByDocumentId(documentId);
        documentRepository.delete(doc);

        auditService.logAdminAction(
                jwt.getSubject(),
                "document",
                documentId,
                "delete_document",
                "Purged document '" + doc.getTitle() + "' and " + tuplesDeleted + " OpenFGA tuple(s)");

        log.info("Document deleted by {}: documentId={}, tuplesDeleted={}",
                jwt.getSubject(), documentId, tuplesDeleted);

        return ResponseEntity.ok(Map.of(
                "documentId", documentId,
                "status", "DELETED",
                "tuplesDeleted", tuplesDeleted
        ));
    }

    // ═══════════════════════════════════════════════════════════
    // AUDIT TRAIL
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/audit")
    @Operation(summary = "Query compliance audit events with optional filters (Admin only)")
    public ResponseEntity<List<Map<String, Object>>> listAuditEvents(
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String actorId,
            @RequestParam(required = false) String decision,
            @RequestParam(defaultValue = "100") int limit) {

        int cappedLimit = Math.max(1, Math.min(limit, 200));
        List<AuditEvent> events = auditEventRepository.findTop200ByOrderByTimestampDesc().stream()
                .filter(e -> eventType == null || eventType.isBlank()
                        || e.getEventType().name().equalsIgnoreCase(eventType.trim()))
                .filter(e -> actorId == null || actorId.isBlank()
                        || (e.getActorId() != null && e.getActorId().toLowerCase().contains(actorId.trim().toLowerCase())))
                .filter(e -> decision == null || decision.isBlank()
                        || (e.getDecision() != null && e.getDecision().name().equalsIgnoreCase(decision.trim())))
                .limit(cappedLimit)
                .toList();

        List<Map<String, Object>> payload = new ArrayList<>();
        for (AuditEvent e : events) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("eventId", e.getEventId());
            row.put("eventType", e.getEventType().name());
            row.put("actorId", e.getActorId());
            row.put("actorType", e.getActorType().name());
            row.put("resourceType", e.getResourceType());
            row.put("resourceId", e.getResourceId());
            row.put("action", e.getAction());
            row.put("decision", e.getDecision() != null ? e.getDecision().name() : null);
            row.put("reason", e.getReason());
            row.put("context", e.getContext());
            row.put("timestamp", e.getTimestamp() != null ? e.getTimestamp().toString() : null);
            payload.add(row);
        }
        return ResponseEntity.ok(payload);
    }

    // ═══════════════════════════════════════════════════════════
    // EXPLAIN ACCESS (OPENFGA EXPAND + CHECK)
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/documents/{documentId}/explain")
    @Operation(summary = "Inspect OpenFGA Expand authorization tree and explain a user's effective access")
    public ResponseEntity<Map<String, Object>> explainDocumentAccess(
            @PathVariable String documentId,
            @RequestParam(required = false) String userId) {

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        String fgaObj = "document:" + documentId;
        Map<String, Object> expandTree = openFgaClient.expand("can_view", fgaObj);
        List<PermissionDTO.PermissionEntry> directTuples =
                tupleManagerService.listObjectPermissions("document", documentId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentId", documentId);
        result.put("documentTitle", doc.getTitle());
        result.put("expandTree", expandTree);
        result.put("directTuples", directTuples);

        if (userId != null && !userId.isBlank()) {
            String fgaUser = "user:" + userId.trim();
            boolean canView = openFgaClient.check(fgaUser, "can_view", fgaObj);
            boolean canEdit = openFgaClient.check(fgaUser, "can_edit", fgaObj);
            boolean isOwner = openFgaClient.check(fgaUser, "owner", fgaObj);
            boolean isBlocked = openFgaClient.check(fgaUser, "blocked", fgaObj);

            List<String> userGroups = new ArrayList<>();
            for (String g : collectKnownGroupIds()) {
                if (openFgaClient.check(fgaUser, "member", "group:" + g)) {
                    userGroups.add(g);
                }
            }

            result.put("userEvaluation", Map.of(
                    "userId", userId.trim(),
                    "canView", canView,
                    "canEdit", canEdit,
                    "owner", isOwner,
                    "blocked", isBlocked,
                    "memberOfGroups", userGroups
            ));
        }

        return ResponseEntity.ok(result);
    }

    // ═══════════════════════════════════════════════════════════
    // FOLDER HIERARCHY & INHERITANCE (OPENFGA)
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/folders")
    @Operation(summary = "List OpenFGA folders, their permissions, and inherited child documents")
    public ResponseEntity<List<Map<String, Object>>> listFolders() {
        Set<String> folderIds = new LinkedHashSet<>(DEFAULT_FOLDERS);
        Map<String, List<Map<String, String>>> childDocsByFolder = new HashMap<>();

        for (Document d : documentRepository.findAll()) {
            for (var entry : tupleManagerService.listObjectPermissions("document", d.getDocumentId())) {
                if ("folder".equalsIgnoreCase(entry.getSubjectType()) && "parent_folder".equals(entry.getRelation())) {
                    String fId = entry.getSubjectId();
                    folderIds.add(fId);
                    childDocsByFolder.computeIfAbsent(fId, k -> new ArrayList<>())
                            .add(Map.of("documentId", d.getDocumentId(), "title", d.getTitle()));
                }
            }
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (String folderId : folderIds) {
            List<PermissionDTO.PermissionEntry> perms =
                    tupleManagerService.listObjectPermissions("folder", folderId);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("folderId", folderId);
            row.put("permissions", perms);
            row.put("documents", childDocsByFolder.getOrDefault(folderId, List.of()));
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/folders/{folderId}/permissions")
    @Operation(summary = "Grant or revoke a permission or parent tuple on an OpenFGA folder")
    public ResponseEntity<Map<String, Object>> updateFolderPermission(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String folderId,
            @RequestBody FolderPermissionRequest request) {

        String subjType = (request.subjectType() != null && !request.subjectType().isBlank())
                ? request.subjectType().trim() : "group";
        String subjId = request.subjectId().trim();
        String rel = (request.relation() != null && !request.relation().isBlank())
                ? request.relation().trim() : "viewer";
        String action = request.action() != null ? request.action().trim().toLowerCase() : "grant";

        if ("revoke".equals(action)) {
            tupleManagerService.deleteRelationship(subjType, subjId, rel, "folder", folderId);
        } else {
            tupleManagerService.writeRelationship(subjType, subjId, rel, "folder", folderId);
        }

        auditService.logAdminAction(jwt.getSubject(), "folder", folderId,
                action + "_folder_permission", subjType + ":" + subjId + "#" + rel);

        return ResponseEntity.ok(Map.of(
                "folderId", folderId,
                "subjectType", subjType,
                "subjectId", subjId,
                "relation", rel,
                "action", action
        ));
    }

    @PostMapping("/documents/{documentId}/folder")
    @Operation(summary = "Attach or detach a document from a parent folder for inherited OpenFGA access")
    public ResponseEntity<Map<String, Object>> setDocumentFolder(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId,
            @RequestBody DocumentFolderRequest request) {

        if (!documentRepository.existsById(documentId)) {
            throw new ResourceNotFoundException("Document", documentId);
        }

        String folderId = request.folderId().trim();
        String action = request.action() != null ? request.action().trim().toLowerCase() : "attach";

        if ("detach".equals(action)) {
            tupleManagerService.deleteRelationship("folder", folderId, "parent_folder", "document", documentId);
        } else {
            tupleManagerService.writeRelationship("folder", folderId, "parent_folder", "document", documentId);
        }

        auditService.logAdminAction(jwt.getSubject(), "document", documentId,
                action + "_parent_folder", "folder:" + folderId);

        return ResponseEntity.ok(Map.of(
                "documentId", documentId,
                "folderId", folderId,
                "action", action
        ));
    }

    // ═══════════════════════════════════════════════════════════
    // GROUP MANAGEMENT
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/groups")
    @Operation(summary = "List groups and their live OpenFGA memberships (Admin only)")
    public ResponseEntity<List<Map<String, Object>>> listGroups() {
        Map<String, Group> dbGroups = new HashMap<>();
        for (Group g : groupRepository.findAll()) {
            dbGroups.put(g.getGroupId(), g);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (String groupId : collectKnownGroupIds()) {
            Group dbGroup = dbGroups.get(groupId);
            List<PermissionDTO.PermissionEntry> members =
                    tupleManagerService.listObjectPermissions("group", groupId);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("groupId", groupId);
            row.put("name", dbGroup != null ? dbGroup.getName() : groupId);
            row.put("groupType", dbGroup != null && dbGroup.getGroupType() != null
                    ? dbGroup.getGroupType().name() : "TEAM");
            row.put("description", dbGroup != null ? dbGroup.getDescription() : null);
            row.put("members", members);
            result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/groups/{groupId}/members")
    @Transactional
    @Operation(summary = "Add a user or nested group member to a group in OpenFGA (Admin only)")
    public ResponseEntity<Map<String, Object>> addGroupMember(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String groupId,
            @RequestBody GroupMemberRequest request) {

        String subjectType = (request.memberType() != null && !request.memberType().isBlank())
                ? request.memberType().trim() : "user";
        String relation = (request.relation() != null && !request.relation().isBlank())
                ? request.relation().trim() : "member";
        String subjectId = request.memberId().trim();

        tupleManagerService.writeRelationship(subjectType, subjectId, relation, "group", groupId);

        if ("user".equalsIgnoreCase(subjectType)) {
            groupRepository.findById(groupId).ifPresent(group ->
                    userRepository.findById(subjectId).ifPresent(user -> {
                        boolean exists = group.getMembers().stream()
                                .anyMatch(m -> m.getUser().getUserId().equals(subjectId));
                        if (!exists) {
                            group.getMembers().add(UserGroupMembership.builder()
                                    .group(group)
                                    .user(user)
                                    .role(UserGroupMembership.MembershipRole.MEMBER)
                                    .build());
                            groupRepository.save(group);
                        }
                    }));
        }

        auditService.logAdminAction(jwt.getSubject(), "group", groupId, "add_member",
                subjectType + ":" + subjectId + "#" + relation);

        return ResponseEntity.ok(Map.of(
                "groupId", groupId,
                "memberType", subjectType,
                "memberId", subjectId,
                "relation", relation,
                "status", "ADDED"
        ));
    }

    @DeleteMapping("/groups/{groupId}/members/{memberId}")
    @Transactional
    @Operation(summary = "Remove a user or nested group member from a group in OpenFGA (Admin only)")
    public ResponseEntity<Map<String, Object>> removeGroupMember(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String groupId,
            @PathVariable String memberId,
            @RequestParam(defaultValue = "user") String memberType,
            @RequestParam(defaultValue = "member") String relation) {

        tupleManagerService.deleteRelationship(memberType, memberId, relation, "group", groupId);

        if ("user".equalsIgnoreCase(memberType)) {
            groupRepository.findById(groupId).ifPresent(group -> {
                group.getMembers().removeIf(m -> m.getUser().getUserId().equals(memberId));
                groupRepository.save(group);
            });
        }

        auditService.logAdminAction(jwt.getSubject(), "group", groupId, "remove_member",
                memberType + ":" + memberId + "#" + relation);

        return ResponseEntity.ok(Map.of(
                "groupId", groupId,
                "memberType", memberType,
                "memberId", memberId,
                "status", "REMOVED"
        ));
    }

    // ═══════════════════════════════════════════════════════════
    // ANALYTICS SUMMARY
    // ═══════════════════════════════════════════════════════════

    @GetMapping("/analytics")
    @Operation(summary = "Get aggregated document, latency, groundedness, and feedback analytics")
    public ResponseEntity<Map<String, Object>> getAnalytics() {
        List<Document> docs = documentRepository.findAll();
        long indexedDocs = docs.stream()
                .filter(d -> d.getIngestionStatus() == Document.IngestionStatus.INDEXED)
                .count();
        long pendingDocs = docs.stream()
                .filter(d -> d.getIngestionStatus() == Document.IngestionStatus.PENDING
                        || d.getIngestionStatus() == Document.IngestionStatus.PROCESSING)
                .count();
        int totalChunks = docs.stream()
                .mapToInt(d -> d.getChunkCount() != null ? d.getChunkCount() : 0)
                .sum();

        List<QueryTrace> traces = queryTraceRepository.findAll();
        List<Double> latencies = traces.stream()
                .map(QueryTrace::getLatencyMs)
                .filter(l -> l != null && l >= 0)
                .sorted(Comparator.naturalOrder())
                .toList();

        double avgLatency = latencies.isEmpty()
                ? 0.0
                : latencies.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double p95Latency = latencies.isEmpty()
                ? 0.0
                : latencies.get(Math.min(latencies.size() - 1, (int) Math.floor(0.95 * (latencies.size() - 1))));

        List<Double> groundednessScores = new ArrayList<>();
        long positiveFeedback = 0;
        long negativeFeedback = 0;

        for (QueryTrace trace : traces) {
            if (trace.getEvalScores() == null || trace.getEvalScores().isBlank()) continue;
            try {
                Map<String, Object> eval = objectMapper.readValue(trace.getEvalScores(), new TypeReference<>() {});
                if (eval.get("groundedness_score") instanceof Number n) {
                    groundednessScores.add(n.doubleValue());
                }
                if (eval.get("user_rating") instanceof Number rating) {
                    if (rating.intValue() > 0) positiveFeedback++;
                    else if (rating.intValue() < 0) negativeFeedback++;
                }
            } catch (Exception ignored) {
            }
        }

        double avgGroundedness = groundednessScores.isEmpty()
                ? 0.0
                : groundednessScores.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalDocuments", docs.size());
        summary.put("indexedDocuments", indexedDocs);
        summary.put("pendingDocuments", pendingDocs);
        summary.put("totalChunks", totalChunks);
        summary.put("totalQueries", traces.size());
        summary.put("avgLatencyMs", Math.round(avgLatency * 100.0) / 100.0);
        summary.put("p95LatencyMs", Math.round(p95Latency * 100.0) / 100.0);
        summary.put("avgGroundedness", Math.round(avgGroundedness * 1000.0) / 1000.0);
        summary.put("positiveFeedback", positiveFeedback);
        summary.put("negativeFeedback", negativeFeedback);
        summary.put("totalAuditEvents", auditEventRepository.count());
        return ResponseEntity.ok(summary);
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS & RECORDS
    // ═══════════════════════════════════════════════════════════

    private Set<String> collectKnownGroupIds() {
        Set<String> ids = new LinkedHashSet<>(DEFAULT_GROUPS);
        for (Group g : groupRepository.findAll()) {
            ids.add(g.getGroupId());
        }
        return ids;
    }

    private String sanitizeFilename(String input) {
        if (input == null || input.isBlank()) return "document";
        return input.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    public record IngestRequest(
            @NotBlank String title,
            String filePath,
            String mimeType,
            String sourceId,
            String content
    ) {}

    public record GroupMemberRequest(
            @NotBlank String memberId,
            String memberType,
            String relation
    ) {}

    public record FolderPermissionRequest(
            @NotBlank String subjectId,
            String subjectType,
            String relation,
            String action
    ) {}

    public record DocumentFolderRequest(
            @NotBlank String folderId,
            String action
    ) {}

    public record RetryOverrideRequest(String content) {}
}

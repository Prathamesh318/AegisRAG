package com.rebac.gateway.controller;

import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.config.RabbitConfig;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.repository.DocumentPermissionRepository;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.TupleManagerService;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Admin endpoints for managing data sources, triggering ingestion,
 * and running evaluation.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Slf4j
public class AdminController {

    private final DocumentRepository documentRepository;
    private final DocumentPermissionRepository documentPermissionRepository;
    private final RabbitTemplate rabbitTemplate;
    private final AuditService auditService;
    private final RagEngineClient ragEngineClient;
    private final TupleManagerService tupleManagerService;

    /**
     * Trigger document ingestion by publishing to the RabbitMQ queue.
     * Supports optional inline `content` so JSON callers can index text directly.
     */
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
        if (request.content() != null && !request.content().isBlank()) {
            message.put("content", request.content());
        }

        rabbitTemplate.convertAndSend(
                RabbitConfig.INGESTION_EXCHANGE,
                RabbitConfig.INGESTION_ROUTING_KEY,
                message
        );

        auditService.logIngestionEvent(userId, documentId, "ingest_triggered", "PENDING");

        log.info("Ingestion triggered by {}: documentId={}, title={}",
                userId, documentId, request.title());

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "documentId", documentId,
                "status", "PENDING",
                "message", "Document ingestion queued"
        ));
    }

    /**
     * Upload a document file (.txt, .md, .pdf, .docx, .json, .csv) via multipart form
     * (usable directly in Swagger UI) and queue it for async indexing.
     */
    @PostMapping(value = "/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a file (.txt, .md, .pdf, .docx) directly from Swagger UI (Admin only)")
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

        Document document = Document.builder()
                .documentId(documentId)
                .title(resolvedTitle)
                .filePath("/uploads/" + originalName)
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
        message.put("content_base64", Base64.getEncoder().encodeToString(file.getBytes()));

        rabbitTemplate.convertAndSend(
                RabbitConfig.INGESTION_EXCHANGE,
                RabbitConfig.INGESTION_ROUTING_KEY,
                message
        );

        auditService.logIngestionEvent(userId, documentId, "upload_triggered", "PENDING");
        log.info("File upload queued by {}: documentId={}, filename={}", userId, documentId, originalName);

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "documentId", documentId,
                "title", resolvedTitle,
                "status", "PENDING",
                "message", "File uploaded and queued for indexing"
        ));
    }

    /**
     * Get ingestion status for a document.
     */
    @GetMapping("/documents/{documentId}/status")
    public ResponseEntity<Map<String, String>> getIngestionStatus(
            @PathVariable String documentId) {

        return documentRepository.findById(documentId)
                .map(doc -> ResponseEntity.ok(Map.of(
                        "documentId", doc.getDocumentId(),
                        "title", doc.getTitle(),
                        "status", doc.getIngestionStatus().name(),
                        "chunkCount", String.valueOf(doc.getChunkCount())
                )))
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * Delete a document and purge its vectors, lexical chunks, graph nodes,
     * OpenFGA relationship tuples, and PostgreSQL metadata (Admin only).
     */
    @DeleteMapping("/documents/{documentId}")
    @Transactional
    @Operation(summary = "Delete a document from all retrieval stores, OpenFGA, and PostgreSQL (Admin only)")
    public ResponseEntity<Map<String, Object>> deleteDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId) {

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        // 1. Purge chunks from Milvus, Elasticsearch, and Neo4j
        try {
            ragEngineClient.deleteDocument(documentId);
        } catch (Exception e) {
            log.warn("rag-engine purge warning for documentId={}: {}", documentId, e.getMessage());
        }

        // 2. Delete OpenFGA tuples & clear affected caches
        int tuplesDeleted = tupleManagerService.deleteAllObjectRelationships("document", documentId);

        // 3. Delete PostgreSQL permission records & document row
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

    public record IngestRequest(
            @NotBlank String title,
            String filePath,
            String mimeType,
            String sourceId,
            String content
    ) {}
}

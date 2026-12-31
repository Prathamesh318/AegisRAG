package com.rebac.gateway.controller;

import java.time.Instant;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.service.TupleManagerService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Internal callback endpoints called by the Python rag-engine service.
 * Secured via network policy (/internal/** is permitted in SecurityConfig).
 */
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
@Slf4j
public class InternalController {

    private final DocumentRepository documentRepository;
    private final TupleManagerService tupleManagerService;

    /**
     * Receive ingestion status updates and optional error details from the Python rag-engine worker.
     */
    @PutMapping("/documents/{documentId}/status")
    public ResponseEntity<Void> updateDocumentStatus(
            @PathVariable String documentId,
            @RequestBody DocumentStatusUpdateRequest request) {

        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        Document.IngestionStatus status = Document.IngestionStatus.valueOf(request.status().toUpperCase());
        document.setIngestionStatus(status);
        if (request.chunkCount() != null) {
            document.setChunkCount(request.chunkCount());
        }
        if (request.retryCount() != null) {
            document.setRetryCount(request.retryCount());
        }
        if (status == Document.IngestionStatus.INDEXED) {
            document.setIngestedAt(Instant.now());
            document.setLastError(null);
        } else if (status == Document.IngestionStatus.PENDING) {
            document.setLastError(null);
        } else if (status == Document.IngestionStatus.ERROR) {
            document.setLastError(
                    request.errorMessage() != null && !request.errorMessage().isBlank()
                            ? request.errorMessage()
                            : "Ingestion failed (routed to DLQ)"
            );
        }
        documentRepository.save(document);

        log.info("Updated document status: documentId={}, status={}, chunkCount={}, retryCount={}",
                documentId, status, request.chunkCount(), request.retryCount());

        return ResponseEntity.ok().build();
    }

    /**
     * Receive extracted permissions from the rag-engine after document ingestion.
     */
    @PostMapping("/permissions/sync")
    public ResponseEntity<Void> syncPermissionsFromIngestion(
            @RequestBody PermissionSyncRequest request) {

        log.info("Syncing {} permissions for document={}",
                request.permissions().size(), request.documentId());

        for (PermissionSyncRequest.PermissionEntry entry : request.permissions()) {
            tupleManagerService.writeRelationship(
                    entry.subjectType(), entry.subjectId(),
                    entry.relation(), "document", request.documentId());
        }

        return ResponseEntity.ok().build();
    }

    public record DocumentStatusUpdateRequest(
            String status,
            Integer chunkCount,
            String errorMessage,
            Integer retryCount
    ) {}

    public record PermissionSyncRequest(
            String documentId,
            List<PermissionEntry> permissions
    ) {
        public record PermissionEntry(String subjectType, String subjectId, String relation) {}
    }
}

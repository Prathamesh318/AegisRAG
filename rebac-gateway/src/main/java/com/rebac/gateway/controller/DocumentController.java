package com.rebac.gateway.controller;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.dto.DocumentDTO;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.AuthorizationService;
import com.rebac.gateway.service.MinioStorageService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Endpoints for viewing, previewing, and downloading documents authorized for the
 * currently authenticated user via OpenFGA.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Documents & Identity", description = "View authorized documents, preview content, and inspect credentials")
public class DocumentController {

    private final AuthorizationService authorizationService;
    private final DocumentRepository documentRepository;
    private final MinioStorageService minioStorageService;
    private final RagEngineClient ragEngineClient;
    private final AuditService auditService;

    @GetMapping("/auth/me")
    @Operation(summary = "Inspect current authenticated user, roles, and accessible document count")
    public ResponseEntity<Map<String, Object>> whoAmI(
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication) {
        String userId = jwt.getSubject();
        Set<String> authorizedIds = authorizationService.getAuthorizedDocumentIds(userId);
        List<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .sorted()
                .toList();

        return ResponseEntity.ok(Map.of(
                "userId", userId,
                "username", jwt.getClaimAsString("preferred_username") != null
                        ? jwt.getClaimAsString("preferred_username") : userId,
                "email", jwt.getClaimAsString("email") != null ? jwt.getClaimAsString("email") : "",
                "roles", roles,
                "authorizedDocumentCount", authorizedIds.size(),
                "authorizedDocumentIds", authorizedIds.stream().sorted().toList()
        ));
    }

    @GetMapping("/documents")
    @Operation(summary = "List all documents the current user is authorized to view via OpenFGA")
    public ResponseEntity<List<DocumentDTO>> listAuthorizedDocuments(@AuthenticationPrincipal Jwt jwt) {
        String userId = jwt.getSubject();
        Set<String> authorizedIds = authorizationService.getAuthorizedDocumentIds(userId);
        if (authorizedIds.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }

        List<DocumentDTO> docs = documentRepository.findAllById(authorizedIds).stream()
                .sorted(Comparator.comparing(Document::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(this::toDTO)
                .collect(Collectors.toList());

        return ResponseEntity.ok(docs);
    }

    @GetMapping("/documents/{documentId}")
    @Operation(summary = "Get a single document if the current user has can_view permission")
    public ResponseEntity<DocumentDTO> getAuthorizedDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId) {
        String userId = jwt.getSubject();
        if (!authorizationService.canUserViewDocument(userId, documentId)) {
            return ResponseEntity.status(403).build();
        }

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        return ResponseEntity.ok(toDTO(doc));
    }

    @GetMapping("/documents/{documentId}/content")
    @Operation(summary = "Preview or download an authorized document from MinIO or indexed chunks")
    public ResponseEntity<?> getAuthorizedDocumentContent(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId,
            @RequestParam(defaultValue = "false") boolean download) {

        String userId = jwt.getSubject();
        if (!authorizationService.canUserViewDocument(userId, documentId)) {
            auditService.logAuthCheck(userId, download ? "download_document" : "preview_document",
                    documentId, "DENY", "Missing OpenFGA can_view");
            return ResponseEntity.status(403).build();
        }

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        auditService.logAuthCheck(userId, download ? "download_document" : "preview_document",
                documentId, "ALLOW", "OpenFGA can_view verified");

        String objectKey = extractMinioKey(doc.getFilePath());
        Optional<MinioStorageService.MinioObject> minioObj = objectKey != null
                ? minioStorageService.getObject(objectKey)
                : Optional.empty();

        if (download && minioObj.isPresent()) {
            MinioStorageService.MinioObject blob = minioObj.get();
            String filename = extractFilename(objectKey, doc.getTitle());
            MediaType mediaType;
            try {
                mediaType = MediaType.parseMediaType(blob.contentType());
            } catch (Exception e) {
                mediaType = MediaType.APPLICATION_OCTET_STREAM;
            }
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename(filename).build().toString())
                    .body(blob.data());
        }

        boolean downloadable = minioObj.isPresent();
        if (minioObj.isPresent() && isTextLike(doc.getMimeType(), doc.getFilePath())) {
            String text = new String(minioObj.get().data(), StandardCharsets.UTF_8);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("documentId", documentId);
            body.put("title", doc.getTitle());
            body.put("source", "MINIO");
            body.put("mimeType", doc.getMimeType());
            body.put("downloadable", true);
            body.put("content", text);
            return ResponseEntity.ok(body);
        }

        Map<String, Object> chunkResp = ragEngineClient.getDocumentChunks(documentId);
        Object rawChunks = chunkResp.get("chunks");
        StringBuilder joined = new StringBuilder();
        if (rawChunks instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) instanceof Map<?, ?> chunk) {
                    Object text = chunk.get("content");
                    if (text != null) {
                        if (joined.length() > 0) joined.append("\n\n---\n\n");
                        joined.append(text);
                    }
                }
            }
        }

        if (download && joined.length() > 0) {
            byte[] bytes = joined.toString().getBytes(StandardCharsets.UTF_8);
            String filename = extractFilename(doc.getFilePath(), doc.getTitle() + ".txt");
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_PLAIN)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename(filename).build().toString())
                    .body(bytes);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("documentId", documentId);
        body.put("title", doc.getTitle());
        body.put("source", downloadable ? "EXTRACTED_CHUNKS" : "INDEXED_CHUNKS");
        body.put("mimeType", doc.getMimeType());
        body.put("downloadable", downloadable || joined.length() > 0);
        body.put("content", joined.length() > 0
                ? joined.toString()
                : "No preview text available yet for this document.");
        return ResponseEntity.ok(body);
    }

    private String extractMinioKey(String filePath) {
        if (filePath == null || !filePath.startsWith("minio://")) {
            return null;
        }
        String rest = filePath.substring("minio://".length());
        int slash = rest.indexOf('/');
        return slash >= 0 ? rest.substring(slash + 1) : null;
    }

    private String extractFilename(String path, String fallback) {
        if (path != null && !path.isBlank()) {
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            if (!name.isBlank()) return name;
        }
        return fallback != null ? fallback.replaceAll("[^A-Za-z0-9._-]", "_") : "document.txt";
    }

    private boolean isTextLike(String mimeType, String filePath) {
        if (mimeType != null) {
            String m = mimeType.toLowerCase();
            if (m.startsWith("text/") || m.contains("json") || m.contains("yaml") || m.contains("xml")) {
                return true;
            }
        }
        if (filePath != null) {
            String p = filePath.toLowerCase();
            return p.endsWith(".txt") || p.endsWith(".md") || p.endsWith(".json")
                    || p.endsWith(".csv") || p.endsWith(".yaml") || p.endsWith(".yml");
        }
        return false;
    }

    private DocumentDTO toDTO(Document doc) {
        return DocumentDTO.builder()
                .documentId(doc.getDocumentId())
                .title(doc.getTitle())
                .mimeType(doc.getMimeType())
                .filePath(doc.getFilePath())
                .sourceId(doc.getDataSource() != null ? doc.getDataSource().getSourceId() : null)
                .ingestionStatus(doc.getIngestionStatus() != null ? doc.getIngestionStatus().name() : null)
                .chunkCount(doc.getChunkCount())
                .ingestedAt(doc.getIngestedAt() != null ? doc.getIngestedAt().toString() : null)
                .createdAt(doc.getCreatedAt() != null ? doc.getCreatedAt().toString() : null)
                .build();
    }
}

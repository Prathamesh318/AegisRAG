package com.rebac.gateway.controller;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rebac.gateway.dto.DocumentDTO;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.service.AuthorizationService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Endpoints for viewing documents authorized for the currently authenticated user,
 * plus inspecting the active JWT identity.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Documents & Identity", description = "View authorized documents and active user credentials")
public class DocumentController {

    private final AuthorizationService authorizationService;
    private final DocumentRepository documentRepository;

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

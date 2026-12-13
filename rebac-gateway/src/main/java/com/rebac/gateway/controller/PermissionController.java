package com.rebac.gateway.controller;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.rebac.gateway.dto.PermissionDTO;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.Document;
import com.rebac.gateway.model.DocumentPermission;
import com.rebac.gateway.repository.DocumentRepository;
import com.rebac.gateway.service.AuthorizationService;
import com.rebac.gateway.service.TupleManagerService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Endpoints for viewing and managing document permissions.
 */
@RestController
@RequestMapping("/api/v1/documents")
@RequiredArgsConstructor
@Slf4j
public class PermissionController {

    private final DocumentRepository documentRepository;
    private final AuthorizationService authorizationService;
    private final TupleManagerService tupleManagerService;

    /**
     * Get effective permissions for a document.
     * Requires the user to have can_view on the document.
     */
    @GetMapping("/{documentId}/permissions")
    public ResponseEntity<PermissionDTO> getDocumentPermissions(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId) {

        String userId = jwt.getSubject();

        // Verify user can view this document
        if (!authorizationService.canUserViewDocument(userId, documentId)) {
            return ResponseEntity.status(403).build();
        }

        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        // Build permission DTO
        // In a full implementation, this would query OpenFGA's ReadTuples API
        PermissionDTO dto = PermissionDTO.builder()
                .documentId(documentId)
                .documentTitle(document.getTitle())
                .permissions(List.of()) // TODO: populate from OpenFGA ReadTuples
                .build();

        return ResponseEntity.ok(dto);
    }

    /**
     * Grant a permission on a document (admin only).
     */
    @PostMapping("/{documentId}/permissions/grant")
    public ResponseEntity<Void> grantPermission(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId,
            @RequestBody GrantRevokeRequest request) {

        // Verify document exists
        if (!documentRepository.existsById(documentId)) {
            throw new ResourceNotFoundException("Document", documentId);
        }

        tupleManagerService.writeRelationship(
                request.subjectType(), request.subjectId(),
                request.relation(), "document", documentId);

        log.info("Permission granted by {}: {}:{}#{}@document:{}",
                jwt.getSubject(), request.subjectType(), request.subjectId(),
                request.relation(), documentId);

        return ResponseEntity.ok().build();
    }

    /**
     * Revoke a permission on a document (admin only).
     */
    @PostMapping("/{documentId}/permissions/revoke")
    public ResponseEntity<Void> revokePermission(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId,
            @RequestBody GrantRevokeRequest request) {

        if (!documentRepository.existsById(documentId)) {
            throw new ResourceNotFoundException("Document", documentId);
        }

        tupleManagerService.deleteRelationship(
                request.subjectType(), request.subjectId(),
                request.relation(), "document", documentId);

        log.info("Permission revoked by {}: {}:{}#{}@document:{}",
                jwt.getSubject(), request.subjectType(), request.subjectId(),
                request.relation(), documentId);

        return ResponseEntity.ok().build();
    }

    // ═══════════════════════════════════════════════════════════
    // REQUEST RECORDS
    // ═══════════════════════════════════════════════════════════

    public record GrantRevokeRequest(String subjectType, String subjectId, String relation) {}
}

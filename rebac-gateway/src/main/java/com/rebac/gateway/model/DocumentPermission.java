package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;

/**
 * Tracks document-level permissions as synced from source systems.
 * These records are the basis for OpenFGA relationship tuples.
 */
@Entity
@Table(name = "document_permissions", indexes = {
    @Index(name = "idx_dp_document", columnList = "document_id"),
    @Index(name = "idx_dp_subject", columnList = "subject_type, subject_id")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class DocumentPermission {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "permission_id", length = 64)
    private String permissionId;

    @Column(name = "document_id", nullable = false, length = 64)
    private String documentId;

    @Column(name = "subject_type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private SubjectType subjectType;

    @Column(name = "subject_id", nullable = false, length = 64)
    private String subjectId;

    @Column(nullable = false, length = 32)
    private String relation;

    @Column(nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private PermissionSource source = PermissionSource.SYNCED;

    @Column(name = "synced_at")
    private Instant syncedAt;

    @PrePersist
    protected void onCreate() {
        if (syncedAt == null) {
            syncedAt = Instant.now();
        }
    }

    public enum SubjectType {
        USER, GROUP, SERVICE_ACCOUNT
    }

    public enum PermissionSource {
        SYNCED, MANUAL, INHERITED
    }
}

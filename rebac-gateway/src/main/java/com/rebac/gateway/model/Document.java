package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;

/**
 * Represents a document registered in the system.
 * Tracks ingestion status, source metadata, and content hashing for change detection.
 */
@Entity
@Table(name = "documents", indexes = {
    @Index(name = "idx_documents_source", columnList = "source_id"),
    @Index(name = "idx_documents_status", columnList = "ingestion_status"),
    @Index(name = "idx_documents_content_hash", columnList = "content_hash")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Document {

    @Id
    @Column(name = "document_id", length = 64)
    private String documentId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_id")
    private DataSource dataSource;

    @Column(name = "source_document_id", length = 512)
    private String sourceDocumentId;

    @Column(nullable = false, length = 512)
    private String title;

    @Column(name = "mime_type", length = 128)
    private String mimeType;

    @Column(name = "file_path", length = 1024)
    private String filePath;

    @Column(nullable = false)
    @Builder.Default
    private Integer version = 1;

    @Column(name = "content_hash", length = 64)
    private String contentHash;

    @Column(name = "source_created_at")
    private Instant sourceCreatedAt;

    @Column(name = "source_modified_at")
    private Instant sourceModifiedAt;

    @Column(name = "ingested_at")
    private Instant ingestedAt;

    @Column(name = "ingestion_status", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private IngestionStatus ingestionStatus = IngestionStatus.PENDING;

    @Column(name = "chunk_count")
    @Builder.Default
    private Integer chunkCount = 0;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "retry_count", nullable = false)
    @Builder.Default
    private Integer retryCount = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public enum IngestionStatus {
        PENDING, PROCESSING, INDEXED, ERROR
    }
}

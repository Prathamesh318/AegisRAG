package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;

/**
 * Represents a configured data source connection (SharePoint, Confluence, S3, etc.).
 */
@Entity
@Table(name = "data_sources")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class DataSource {

    @Id
    @Column(name = "source_id", length = 64)
    private String sourceId;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "source_type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private SourceType sourceType;

    @Column(name = "connection_config", columnDefinition = "TEXT")
    private String connectionConfig;

    @Column(name = "sync_schedule", length = 64)
    private String syncSchedule;

    @Column(name = "last_synced")
    private Instant lastSynced;

    @Column(nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private SourceStatus status = SourceStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public enum SourceType {
        SHAREPOINT, CONFLUENCE, S3, GDRIVE, DATABASE, FILESYSTEM
    }

    public enum SourceStatus {
        ACTIVE, PAUSED, ERROR
    }
}

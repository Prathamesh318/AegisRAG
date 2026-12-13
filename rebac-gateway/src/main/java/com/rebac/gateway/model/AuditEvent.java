package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Append-only audit event for compliance and security monitoring.
 * No UPDATE or DELETE operations are permitted on this entity.
 */
@Entity
@Table(name = "audit_events", indexes = {
    @Index(name = "idx_ae_actor", columnList = "actor_id"),
    @Index(name = "idx_ae_resource", columnList = "resource_type, resource_id"),
    @Index(name = "idx_ae_type", columnList = "event_type"),
    @Index(name = "idx_ae_timestamp", columnList = "timestamp")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "event_id", length = 64)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 64)
    @Enumerated(EnumType.STRING)
    private EventType eventType;

    @Column(name = "actor_id", nullable = false, length = 64)
    private String actorId;

    @Column(name = "actor_type", nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    private ActorType actorType;

    @Column(name = "resource_type", length = 64)
    private String resourceType;

    @Column(name = "resource_id", length = 64)
    private String resourceId;

    @Column(nullable = false, length = 128)
    private String action;

    @Column(length = 16)
    @Enumerated(EnumType.STRING)
    private Decision decision;

    @Column(length = 512)
    private String reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String context;

    @Column(nullable = false, updatable = false)
    private Instant timestamp;

    @PrePersist
    protected void onCreate() {
        if (timestamp == null) {
            timestamp = Instant.now();
        }
    }

    public enum EventType {
        AUTH_CHECK, QUERY, RETRIEVAL, GENERATION,
        PERMISSION_GRANT, PERMISSION_REVOKE,
        ADMIN_ACTION, INGESTION, USER_LOGIN
    }

    public enum ActorType {
        USER, SERVICE, SYSTEM
    }

    public enum Decision {
        ALLOW, DENY
    }
}

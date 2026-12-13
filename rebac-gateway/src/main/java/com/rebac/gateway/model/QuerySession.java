package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;

/**
 * Represents a conversation session for multi-turn interactions.
 */
@Entity
@Table(name = "query_sessions", indexes = {
    @Index(name = "idx_qs_user", columnList = "user_id"),
    @Index(name = "idx_qs_status", columnList = "status")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class QuerySession {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "session_id", length = 64)
    private String sessionId;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(nullable = false, length = 32)
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private SessionStatus status = SessionStatus.ACTIVE;

    @PrePersist
    protected void onCreate() {
        if (startedAt == null) {
            startedAt = Instant.now();
        }
    }

    public enum SessionStatus {
        ACTIVE, COMPLETED, ERROR
    }
}

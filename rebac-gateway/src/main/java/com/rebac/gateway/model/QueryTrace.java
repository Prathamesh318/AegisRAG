package com.rebac.gateway.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Records a single query execution trace for observability and debugging.
 * Stores the full pipeline details: original query, rewritten query,
 * authorized documents, retrieved chunks, LLM response, and citations.
 */
@Entity
@Table(name = "query_traces", indexes = {
    @Index(name = "idx_qt_session", columnList = "session_id"),
    @Index(name = "idx_qt_created", columnList = "created_at")
})
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class QueryTrace {

    @Id
    @Column(name = "trace_id", length = 64)
    private String traceId;

    @Column(name = "session_id", length = 64)
    private String sessionId;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "original_query", nullable = false, columnDefinition = "TEXT")
    private String originalQuery;

    @Column(name = "rewritten_query", columnDefinition = "TEXT")
    private String rewrittenQuery;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "authorized_doc_ids", columnDefinition = "jsonb")
    private String authorizedDocIds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retrieved_chunk_ids", columnDefinition = "jsonb")
    private String retrievedChunkIds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "reranked_chunk_ids", columnDefinition = "jsonb")
    private String rerankedChunkIds;

    @Column(name = "llm_response", columnDefinition = "TEXT")
    private String llmResponse;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "citations", columnDefinition = "jsonb")
    private String citations;

    @Column(name = "latency_ms")
    private Double latencyMs;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "eval_scores", columnDefinition = "jsonb")
    private String evalScores;

    @Column(name = "retrieval_strategy", length = 32)
    private String retrievalStrategy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}

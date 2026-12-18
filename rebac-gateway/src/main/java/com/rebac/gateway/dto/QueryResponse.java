package com.rebac.gateway.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.*;

/**
 * Response DTO for a completed query, including the answer,
 * citations, trace ID, and performance metrics.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class QueryResponse {

    private String answer;
    private List<Citation> citations;

    @JsonAlias("trace_id")
    private String traceId;

    @JsonAlias("latency_ms")
    private Double latencyMs;

    @JsonAlias("retrieval_strategy")
    private String retrievalStrategy;

    @JsonAlias("rewritten_query")
    private String rewrittenQuery;

    @JsonAlias("session_id")
    private String sessionId;

    @JsonAlias("eval_scores")
    private Map<String, Object> evalScores;

    @JsonAlias("guardrail_issues")
    private List<String> guardrailIssues;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class Citation {
        private Integer index;

        @JsonAlias("document_title")
        private String documentTitle;

        @JsonAlias("chunk_preview")
        private String chunkPreview;

        @JsonAlias("document_id")
        private String documentId;

        @JsonAlias("relevance_score")
        private Double relevanceScore;
    }
}

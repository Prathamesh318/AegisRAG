package com.rebac.gateway.dto;

import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.*;

/**
 * Internal DTO sent from Spring Boot to the Python rag-engine.
 * Uses snake_case JSON property names to match FastAPI's Pydantic schema.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class InternalQueryRequest {

    @JsonProperty("user_id")
    private String userId;

    private String query;

    @JsonProperty("authorized_doc_ids")
    private Set<String> authorizedDocIds;

    @JsonProperty("session_id")
    private String sessionId;

    private InternalQueryOptions options;

    @JsonProperty("conversation_history")
    private List<HistoryTurn> conversationHistory;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class HistoryTurn {
        private String role;
        private String content;
    }

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class InternalQueryOptions {
        @JsonProperty("retrieval_strategy")
        private String retrievalStrategy;

        @JsonProperty("max_sources")
        private Integer maxSources;

        private Boolean stream;

        public static InternalQueryOptions from(QueryRequest.QueryOptions source) {
            if (source == null) {
                return null;
            }
            return InternalQueryOptions.builder()
                    .retrievalStrategy(source.getRetrievalStrategy())
                    .maxSources(source.getMaxSources())
                    .stream(source.getStream())
                    .build();
        }
    }
}

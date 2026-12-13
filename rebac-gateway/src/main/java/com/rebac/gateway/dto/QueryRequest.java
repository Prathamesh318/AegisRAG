package com.rebac.gateway.dto;

import java.util.Map;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * Request DTO for submitting a natural language query.
 */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class QueryRequest {

    @NotBlank(message = "Query must not be blank")
    @Size(max = 4096, message = "Query must not exceed 4096 characters")
    private String query;

    private String sessionId;

    private QueryOptions options;

    @Getter @Setter
    @NoArgsConstructor @AllArgsConstructor
    @Builder
    public static class QueryOptions {
        @Builder.Default
        private String retrievalStrategy = "auto";

        @Builder.Default
        private Integer maxSources = 5;

        @Builder.Default
        private Boolean stream = false;
    }
}

package com.rebac.gateway.client;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import com.rebac.gateway.dto.InternalQueryRequest;
import com.rebac.gateway.dto.QueryResponse;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * HTTP client for communicating with the Python rag-engine service.
 *
 * <p>Uses Spring WebClient (non-blocking) to send pre-authorized
 * queries and receive RAG responses.
 */
@Component
@Slf4j
public class RagEngineClient {

    @Value("${app.rag-engine.base-url:http://localhost:8000}")
    private String baseUrl;

    @Value("${app.rag-engine.timeout-seconds:30}")
    private int timeoutSeconds;

    private WebClient webClient;

    @PostConstruct
    void init() {
        this.webClient = WebClient.builder()
                .baseUrl(baseUrl)
                .build();
        log.info("RagEngineClient initialized with base URL: {}", baseUrl);
    }

    /**
     * Forward a pre-authorized query to the Python rag-engine.
     *
     * @param request the internal query request with authorized doc IDs
     * @return the query response from the rag-engine
     */
    public QueryResponse query(InternalQueryRequest request) {
        log.debug("Forwarding query to rag-engine for user: {}", request.getUserId());

        return webClient.post()
                .uri("/internal/query")
                .bodyValue(request)
                .retrieve()
                .bodyToMono(QueryResponse.class)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .doOnError(e -> log.error("Error calling rag-engine: {}", e.getMessage()))
                .block();
    }

    /**
     * Delete all indexed chunks for a document across Milvus, Elasticsearch, and Neo4j.
     */
    public void deleteDocument(String documentId) {
        log.debug("Deleting indexed chunks in rag-engine for documentId={}", documentId);
        webClient.delete()
                .uri("/internal/documents/{documentId}", documentId)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .doOnError(e -> log.error("Error deleting document in rag-engine: {}", e.getMessage()))
                .block();
    }

    /**
     * Check if the rag-engine service is healthy.
     *
     * @return true if the service is reachable and healthy
     */
    public boolean isHealthy() {
        try {
            webClient.get()
                    .uri("/health")
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofSeconds(5))
                    .block();
            return true;
        } catch (Exception e) {
            log.warn("rag-engine health check failed: {}", e.getMessage());
            return false;
        }
    }
}

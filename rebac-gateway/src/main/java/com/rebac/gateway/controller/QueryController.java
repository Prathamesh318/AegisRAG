package com.rebac.gateway.controller;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.dto.InternalQueryRequest;
import com.rebac.gateway.dto.QueryRequest;
import com.rebac.gateway.dto.QueryResponse;
import com.rebac.gateway.model.QueryTrace;
import com.rebac.gateway.repository.QueryTraceRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.AuthorizationService;

import io.micrometer.core.annotation.Timed;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Public query endpoint. Authenticates the user, resolves authorized documents
 * via the ReBAC engine, and delegates the RAG pipeline to the Python rag-engine.
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Slf4j
public class QueryController {

    private final AuthorizationService authorizationService;
    private final RagEngineClient ragEngineClient;
    private final QueryTraceRepository queryTraceRepository;
    private final AuditService auditService;

    /**
     * Submit a natural language query.
     *
     * <p>Flow:
     * <ol>
     *   <li>Extract user ID from JWT</li>
     *   <li>Resolve authorized document IDs (cache → OpenFGA)</li>
     *   <li>Forward query + authorized IDs to Python rag-engine</li>
     *   <li>Save query trace in PostgreSQL</li>
     *   <li>Audit log the query</li>
     *   <li>Return answer with citations</li>
     * </ol>
     */
    @PostMapping("/query")
    @Timed(value = "rebac.query.duration", description = "End-to-end query duration")
    public ResponseEntity<QueryResponse> query(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody QueryRequest request) {

        String userId = jwt.getSubject();
        log.info("Query received from user={}: {}", userId, truncate(request.getQuery(), 100));

        // 1. Get authorized document IDs (cache-first)
        Set<String> authorizedIds = authorizationService.getAuthorizedDocumentIds(userId);

        if (authorizedIds.isEmpty()) {
            log.warn("User {} has no authorized documents", userId);
            return ResponseEntity.ok(QueryResponse.builder()
                    .answer("You do not have access to any documents. Please contact your administrator.")
                    .traceId(UUID.randomUUID().toString())
                    .latencyMs(0.0)
                    .build());
        }

        // 2. Load recent conversation history for multi-turn memory (if sessionId provided)
        List<InternalQueryRequest.HistoryTurn> history = loadConversationHistory(request.getSessionId());

        // 3. Forward to Python rag-engine with pre-authorized doc IDs
        InternalQueryRequest internalRequest = InternalQueryRequest.builder()
                .userId(userId)
                .query(request.getQuery())
                .authorizedDocIds(authorizedIds)
                .sessionId(request.getSessionId())
                .options(InternalQueryRequest.InternalQueryOptions.from(request.getOptions()))
                .conversationHistory(history)
                .build();

        QueryResponse response = ragEngineClient.query(internalRequest);

        // 3. Save query trace
        saveQueryTrace(userId, request, response, authorizedIds);

        // 4. Audit log
        auditService.logQueryEvent(userId, request.getQuery(),
                response.getTraceId(), response.getLatencyMs(), authorizedIds.size());

        log.info("Query completed for user={}: traceId={}, latency={}ms",
                userId, response.getTraceId(), response.getLatencyMs());

        return ResponseEntity.ok(response);
    }

    /**
     * Retrieve a previous query result by trace ID.
     */
    @GetMapping("/query/{traceId}")
    public ResponseEntity<QueryTrace> getQueryTrace(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String traceId) {

        String userId = jwt.getSubject();
        return queryTraceRepository.findById(traceId)
                .filter(trace -> trace.getUserId().equals(userId))
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    private void saveQueryTrace(String userId, QueryRequest request,
                                QueryResponse response, Set<String> authorizedIds) {
        try {
            QueryTrace trace = QueryTrace.builder()
                    .traceId(response.getTraceId())
                    .sessionId(request.getSessionId())
                    .userId(userId)
                    .originalQuery(request.getQuery())
                    .llmResponse(response.getAnswer())
                    .latencyMs(response.getLatencyMs())
                    .retrievalStrategy(response.getRetrievalStrategy())
                    .build();

            queryTraceRepository.save(trace);
        } catch (Exception e) {
            log.error("Failed to save query trace: {}", e.getMessage());
        }
    }

    private List<InternalQueryRequest.HistoryTurn> loadConversationHistory(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        List<QueryTrace> traces = queryTraceRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        int start = Math.max(0, traces.size() - 5);
        List<InternalQueryRequest.HistoryTurn> turns = new ArrayList<>();
        for (int i = start; i < traces.size(); i++) {
            QueryTrace t = traces.get(i);
            if (t.getOriginalQuery() != null && !t.getOriginalQuery().isBlank()) {
                turns.add(InternalQueryRequest.HistoryTurn.builder()
                        .role("user")
                        .content(t.getOriginalQuery())
                        .build());
            }
            if (t.getLlmResponse() != null && !t.getLlmResponse().isBlank()) {
                turns.add(InternalQueryRequest.HistoryTurn.builder()
                        .role("assistant")
                        .content(t.getLlmResponse())
                        .build());
            }
        }
        return turns;
    }

    private String truncate(String s, int maxLen) {
        return s != null && s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }
}

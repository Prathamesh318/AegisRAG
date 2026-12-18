package com.rebac.gateway.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rebac.gateway.client.RagEngineClient;
import com.rebac.gateway.dto.InternalQueryRequest;
import com.rebac.gateway.dto.QueryRequest;
import com.rebac.gateway.dto.QueryResponse;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.QueryTrace;
import com.rebac.gateway.repository.QueryTraceRepository;
import com.rebac.gateway.service.AuditService;
import com.rebac.gateway.service.AuthorizationService;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Public query endpoints. Authenticates the user, resolves authorized documents
 * via OpenFGA, and delegates sync or SSE-streamed RAG pipelines to rag-engine.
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
    private final ObjectMapper objectMapper;

    @PostMapping("/query")
    @Timed(value = "rebac.query.duration", description = "End-to-end query duration")
    public ResponseEntity<QueryResponse> query(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody QueryRequest request) {

        String userId = jwt.getSubject();
        log.info("Query received from user={}: {}", userId, truncate(request.getQuery(), 100));

        Set<String> authorizedIds = authorizationService.getAuthorizedDocumentIds(userId);
        if (authorizedIds.isEmpty()) {
            log.warn("User {} has no authorized documents", userId);
            return ResponseEntity.ok(QueryResponse.builder()
                    .answer("You do not have access to any documents. Please contact your administrator.")
                    .traceId(UUID.randomUUID().toString())
                    .latencyMs(0.0)
                    .build());
        }

        InternalQueryRequest internalRequest = buildInternalRequest(userId, request, authorizedIds);
        QueryResponse response = ragEngineClient.query(internalRequest);

        saveQueryTrace(userId, request, response, authorizedIds);
        auditService.logQueryEvent(userId, request.getQuery(),
                response.getTraceId(), response.getLatencyMs(), authorizedIds.size());

        log.info("Query completed for user={}: traceId={}, latency={}ms",
                userId, response.getTraceId(), response.getLatencyMs());

        return ResponseEntity.ok(response);
    }

    /**
     * Stream a natural language query token-by-token over Server-Sent Events (SSE).
     */
    @PostMapping(value = "/query/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Execute a ReBAC-filtered RAG query and stream tokens via SSE")
    public SseEmitter streamQuery(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody QueryRequest request) {

        String userId = jwt.getSubject();
        SseEmitter emitter = new SseEmitter(120_000L);
        Set<String> authorizedIds = authorizationService.getAuthorizedDocumentIds(userId);

        if (authorizedIds.isEmpty()) {
            try {
                String traceId = UUID.randomUUID().toString();
                String msg = "You do not have access to any documents. Please contact your administrator.";
                emitter.send(SseEmitter.event().name("meta").data(
                        objectMapper.writeValueAsString(Map.of(
                                "trace_id", traceId,
                                "retrieval_strategy", "none",
                                "citations", List.of()))));
                emitter.send(SseEmitter.event().name("token").data(
                        objectMapper.writeValueAsString(Map.of("text", msg))));
                emitter.send(SseEmitter.event().name("done").data(
                        objectMapper.writeValueAsString(Map.of(
                                "trace_id", traceId,
                                "answer", msg,
                                "citations", List.of(),
                                "latency_ms", 0.0,
                                "retrieval_strategy", "none"))));
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
            return emitter;
        }

        InternalQueryRequest internalRequest = buildInternalRequest(userId, request, authorizedIds);
        ragEngineClient.streamQuery(internalRequest).subscribe(
                (ServerSentEvent<String> sse) -> {
                    try {
                        String eventName = sse.event() != null ? sse.event() : "message";
                        String data = sse.data() != null ? sse.data() : "{}";
                        emitter.send(SseEmitter.event().name(eventName).data(data));

                        if ("done".equals(eventName)) {
                            QueryResponse completed = objectMapper.readValue(data, QueryResponse.class);
                            saveQueryTrace(userId, request, completed, authorizedIds);
                            double latency = completed.getLatencyMs() != null ? completed.getLatencyMs() : 0.0;
                            auditService.logQueryEvent(userId, request.getQuery(),
                                    completed.getTraceId(), latency, authorizedIds.size());
                            emitter.complete();
                        }
                    } catch (Exception e) {
                        log.warn("SSE forward error for user={}: {}", userId, e.getMessage());
                        emitter.completeWithError(e);
                    }
                },
                error -> {
                    log.error("SSE stream error for user={}: {}", userId, error.getMessage());
                    emitter.completeWithError(error);
                },
                emitter::complete
        );

        return emitter;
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

    /**
     * Submit user quality feedback (+1 / -1) for a completed query trace.
     */
    @PostMapping("/query/{traceId}/feedback")
    @Operation(summary = "Rate a RAG response (+1 helpful, -1 unhelpful) on its trace")
    public ResponseEntity<Map<String, Object>> submitFeedback(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String traceId,
            @Valid @RequestBody FeedbackRequest request) {

        String userId = jwt.getSubject();
        QueryTrace trace = queryTraceRepository.findById(traceId)
                .orElseThrow(() -> new ResourceNotFoundException("QueryTrace", traceId));

        if (!userId.equals(trace.getUserId())) {
            return ResponseEntity.status(403).build();
        }

        Map<String, Object> evalMap = parseJsonMap(trace.getEvalScores());
        evalMap.put("user_rating", request.rating());
        if (request.comment() != null && !request.comment().isBlank()) {
            evalMap.put("user_comment", request.comment().trim());
        }
        evalMap.put("feedback_at", Instant.now().toString());

        trace.setEvalScores(toJsonString(evalMap));
        queryTraceRepository.save(trace);

        auditService.logAdminAction(userId, "query", traceId, "query_feedback",
                "rating=" + request.rating());

        return ResponseEntity.ok(Map.of(
                "traceId", traceId,
                "evalScores", evalMap
        ));
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    private InternalQueryRequest buildInternalRequest(
            String userId, QueryRequest request, Set<String> authorizedIds) {
        List<InternalQueryRequest.HistoryTurn> history = loadConversationHistory(request.getSessionId());
        return InternalQueryRequest.builder()
                .userId(userId)
                .query(request.getQuery())
                .authorizedDocIds(authorizedIds)
                .sessionId(request.getSessionId())
                .options(InternalQueryRequest.InternalQueryOptions.from(request.getOptions()))
                .conversationHistory(history)
                .build();
    }

    private void saveQueryTrace(String userId, QueryRequest request,
                                QueryResponse response, Set<String> authorizedIds) {
        try {
            QueryTrace trace = QueryTrace.builder()
                    .traceId(response.getTraceId())
                    .sessionId(request.getSessionId())
                    .userId(userId)
                    .originalQuery(request.getQuery())
                    .rewrittenQuery(response.getRewrittenQuery())
                    .authorizedDocIds(toJsonString(authorizedIds))
                    .llmResponse(response.getAnswer())
                    .citations(response.getCitations() != null ? toJsonString(response.getCitations()) : null)
                    .evalScores(response.getEvalScores() != null ? toJsonString(response.getEvalScores()) : null)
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

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String toJsonString(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return null;
        }
    }

    private String truncate(String s, int maxLen) {
        return s != null && s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }

    public record FeedbackRequest(@Min(-1) @Max(1) int rating, String comment) {}
}

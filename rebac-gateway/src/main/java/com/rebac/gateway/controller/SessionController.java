package com.rebac.gateway.controller;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.rebac.gateway.dto.SessionDTO;
import com.rebac.gateway.exception.ResourceNotFoundException;
import com.rebac.gateway.model.QuerySession;
import com.rebac.gateway.model.QueryTrace;
import com.rebac.gateway.repository.QuerySessionRepository;
import com.rebac.gateway.repository.QueryTraceRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Session management endpoints for multi-turn conversations.
 */
@RestController
@RequestMapping("/api/v1/sessions")
@RequiredArgsConstructor
@Slf4j
public class SessionController {

    private final QuerySessionRepository sessionRepository;
    private final QueryTraceRepository queryTraceRepository;

    /**
     * Create a new conversation session.
     */
    @PostMapping
    public ResponseEntity<SessionDTO> createSession(@AuthenticationPrincipal Jwt jwt) {
        String userId = jwt.getSubject();

        QuerySession session = QuerySession.builder()
                .userId(userId)
                .status(QuerySession.SessionStatus.ACTIVE)
                .build();

        session = sessionRepository.save(session);

        log.info("Session created: sessionId={}, user={}", session.getSessionId(), userId);

        return ResponseEntity.status(HttpStatus.CREATED).body(toDTO(session));
    }

    /**
     * List all sessions for the authenticated user.
     */
    @GetMapping
    public ResponseEntity<List<SessionDTO>> listSessions(@AuthenticationPrincipal Jwt jwt) {
        String userId = jwt.getSubject();

        List<SessionDTO> sessions = sessionRepository
                .findByUserIdOrderByStartedAtDesc(userId)
                .stream()
                .map(this::toDTO)
                .collect(Collectors.toList());

        return ResponseEntity.ok(sessions);
    }

    /**
     * Get conversation history for a session.
     */
    @GetMapping("/{sessionId}/history")
    public ResponseEntity<List<QueryTrace>> getSessionHistory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String sessionId) {

        String userId = jwt.getSubject();

        // Verify session belongs to user
        QuerySession session = sessionRepository.findById(sessionId)
                .filter(s -> s.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Session", sessionId));

        List<QueryTrace> history = queryTraceRepository
                .findBySessionIdOrderByCreatedAtAsc(sessionId);

        return ResponseEntity.ok(history);
    }

    /**
     * End a conversation session.
     */
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> endSession(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String sessionId) {

        String userId = jwt.getSubject();

        QuerySession session = sessionRepository.findById(sessionId)
                .filter(s -> s.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Session", sessionId));

        session.setStatus(QuerySession.SessionStatus.COMPLETED);
        session.setEndedAt(Instant.now());
        sessionRepository.save(session);

        log.info("Session ended: sessionId={}, user={}", sessionId, userId);
        return ResponseEntity.noContent().build();
    }

    // ═══════════════════════════════════════════════════════════

    private SessionDTO toDTO(QuerySession session) {
        return SessionDTO.builder()
                .sessionId(session.getSessionId())
                .userId(session.getUserId())
                .startedAt(session.getStartedAt())
                .endedAt(session.getEndedAt())
                .status(session.getStatus().name())
                .build();
    }
}

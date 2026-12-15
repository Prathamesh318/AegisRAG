package com.rebac.gateway.repository;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.AuditEvent;

/**
 * Repository for audit events. Note: This repository intentionally
 * does NOT expose delete or update methods to enforce append-only semantics.
 */
@Repository
public interface AuditEventRepository extends JpaRepository<AuditEvent, String> {
    List<AuditEvent> findTop200ByOrderByTimestampDesc();
    List<AuditEvent> findByActorIdOrderByTimestampDesc(String actorId);
    List<AuditEvent> findByEventTypeOrderByTimestampDesc(AuditEvent.EventType eventType);
    List<AuditEvent> findByResourceTypeAndResourceIdOrderByTimestampDesc(
            String resourceType, String resourceId);
    List<AuditEvent> findByTimestampBetween(Instant start, Instant end);
}

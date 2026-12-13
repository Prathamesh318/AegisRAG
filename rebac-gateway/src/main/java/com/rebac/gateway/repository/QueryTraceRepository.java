package com.rebac.gateway.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.QueryTrace;

@Repository
public interface QueryTraceRepository extends JpaRepository<QueryTrace, String> {
    List<QueryTrace> findBySessionIdOrderByCreatedAtAsc(String sessionId);
    List<QueryTrace> findByUserIdOrderByCreatedAtDesc(String userId);
}

package com.rebac.gateway.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.QuerySession;

@Repository
public interface QuerySessionRepository extends JpaRepository<QuerySession, String> {
    List<QuerySession> findByUserIdOrderByStartedAtDesc(String userId);
    List<QuerySession> findByUserIdAndStatus(String userId, QuerySession.SessionStatus status);
}

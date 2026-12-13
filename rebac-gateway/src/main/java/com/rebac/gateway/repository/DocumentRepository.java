package com.rebac.gateway.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.Document;

@Repository
public interface DocumentRepository extends JpaRepository<Document, String> {
    List<Document> findByIngestionStatus(Document.IngestionStatus status);

    @Query("SELECT d FROM Document d WHERE d.dataSource.sourceId = :sourceId")
    List<Document> findByDataSourceId(String sourceId);

    boolean existsByContentHash(String contentHash);
}

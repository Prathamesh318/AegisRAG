package com.rebac.gateway.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.rebac.gateway.model.DocumentPermission;

@Repository
public interface DocumentPermissionRepository extends JpaRepository<DocumentPermission, String> {
    List<DocumentPermission> findByDocumentId(String documentId);
    List<DocumentPermission> findBySubjectTypeAndSubjectId(
            DocumentPermission.SubjectType subjectType, String subjectId);
    void deleteByDocumentId(String documentId);
}

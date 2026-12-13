package com.rebac.gateway.service;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.rebac.gateway.dto.WebhookEvent;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("PermissionSyncService Tests")
class PermissionSyncServiceTest {

    @Mock
    private TupleManagerService tupleManagerService;

    @Mock
    private AuthCacheService authCacheService;

    @Mock
    private AuditService auditService;

    @InjectMocks
    private PermissionSyncService permissionSyncService;

    @Test
    @DisplayName("should grant permissions for GRANT action")
    void shouldGrantPermissions() {
        // Given
        WebhookEvent event = WebhookEvent.builder()
                .action("GRANT")
                .resourceType("document")
                .resourceId("doc123")
                .relation("viewer")
                .subjects(List.of(
                        WebhookEvent.Subject.builder().type("user").id("alice").build(),
                        WebhookEvent.Subject.builder().type("user").id("bob").build()
                ))
                .build();

        // When
        permissionSyncService.processPermissionChange(event);

        // Then
        verify(tupleManagerService).writeRelationship("user", "alice", "viewer", "document", "doc123");
        verify(tupleManagerService).writeRelationship("user", "bob", "viewer", "document", "doc123");
        verify(authCacheService).invalidateUsers(anySet());
    }

    @Test
    @DisplayName("should revoke permissions for REVOKE action")
    void shouldRevokePermissions() {
        // Given
        WebhookEvent event = WebhookEvent.builder()
                .action("REVOKE")
                .resourceType("document")
                .resourceId("doc123")
                .relation("viewer")
                .subjects(List.of(
                        WebhookEvent.Subject.builder().type("user").id("alice").build()
                ))
                .build();

        // When
        permissionSyncService.processPermissionChange(event);

        // Then
        verify(tupleManagerService).deleteRelationship("user", "alice", "viewer", "document", "doc123");
    }

    @Test
    @DisplayName("should handle batch sync events")
    void shouldHandleBatchSync() {
        // Given
        WebhookEvent event1 = WebhookEvent.builder()
                .action("GRANT")
                .resourceType("document").resourceId("doc1")
                .relation("viewer")
                .subjects(List.of(
                        WebhookEvent.Subject.builder().type("user").id("alice").build()
                ))
                .build();

        WebhookEvent event2 = WebhookEvent.builder()
                .action("REVOKE")
                .resourceType("document").resourceId("doc2")
                .relation("editor")
                .subjects(List.of(
                        WebhookEvent.Subject.builder().type("group").id("engineering").build()
                ))
                .build();

        // When
        permissionSyncService.processBatchSync(List.of(event1, event2));

        // Then
        verify(tupleManagerService).writeRelationship("user", "alice", "viewer", "document", "doc1");
        verify(tupleManagerService).deleteRelationship("group", "engineering", "editor", "document", "doc2");
    }

    @Test
    @DisplayName("should handle group subjects without user cache invalidation")
    void shouldHandleGroupSubjects() {
        // Given
        WebhookEvent event = WebhookEvent.builder()
                .action("GRANT")
                .resourceType("document")
                .resourceId("doc123")
                .relation("viewer")
                .subjects(List.of(
                        WebhookEvent.Subject.builder().type("group").id("engineering").build()
                ))
                .build();

        // When
        permissionSyncService.processPermissionChange(event);

        // Then
        verify(tupleManagerService).writeRelationship("group", "engineering", "viewer", "document", "doc123");
        // No user cache invalidation for group subjects
        verify(authCacheService, never()).invalidateUsers(anySet());
    }
}

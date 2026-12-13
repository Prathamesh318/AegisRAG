package com.rebac.gateway.service;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.rebac.gateway.client.OpenFgaClientWrapper;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthorizationService Tests")
class AuthorizationServiceTest {

    @Mock
    private OpenFgaClientWrapper openFgaClient;

    @Mock
    private AuthCacheService authCacheService;

    @Mock
    private AuditService auditService;

    private AuthorizationService authorizationService;

    @BeforeEach
    void setup() {
        authorizationService = new AuthorizationService(
                openFgaClient, authCacheService, auditService, new SimpleMeterRegistry());
    }

    // ═══════════════════════════════════════════════════════════
    // getAuthorizedDocumentIds
    // ═══════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getAuthorizedDocumentIds")
    class GetAuthorizedDocumentIds {

        @Test
        @DisplayName("should return cached result when cache hit")
        void shouldReturnCachedResultOnHit() {
            // Given
            Set<String> cachedIds = Set.of("doc1", "doc2", "doc3");
            when(authCacheService.getCachedAuthorizedDocIds("alice")).thenReturn(cachedIds);

            // When
            Set<String> result = authorizationService.getAuthorizedDocumentIds("alice");

            // Then
            assertThat(result).containsExactlyInAnyOrder("doc1", "doc2", "doc3");
            verify(openFgaClient, never()).listObjects(anyString(), anyString(), anyString());
            verify(authCacheService, never()).cacheAuthorizedDocIds(anyString(), anySet());
        }

        @Test
        @DisplayName("should query OpenFGA and cache on cache miss")
        void shouldQueryOpenFgaOnCacheMiss() {
            // Given
            when(authCacheService.getCachedAuthorizedDocIds("alice")).thenReturn(null);
            when(openFgaClient.listObjects("user:alice", "can_view", "document"))
                    .thenReturn(List.of("document:doc1", "document:doc2"));

            // When
            Set<String> result = authorizationService.getAuthorizedDocumentIds("alice");

            // Then
            assertThat(result).containsExactlyInAnyOrder("doc1", "doc2");
            verify(authCacheService).cacheAuthorizedDocIds(eq("alice"), anySet());
        }

        @Test
        @DisplayName("should return empty set when user has no access")
        void shouldReturnEmptySetNoAccess() {
            // Given
            when(authCacheService.getCachedAuthorizedDocIds("bob")).thenReturn(null);
            when(openFgaClient.listObjects("user:bob", "can_view", "document"))
                    .thenReturn(List.of());

            // When
            Set<String> result = authorizationService.getAuthorizedDocumentIds("bob");

            // Then
            assertThat(result).isEmpty();
        }
    }

    // ═══════════════════════════════════════════════════════════
    // canUserViewDocument
    // ═══════════════════════════════════════════════════════════

    @Nested
    @DisplayName("canUserViewDocument")
    class CanUserViewDocument {

        @Test
        @DisplayName("should use cache when available")
        void shouldUseCacheWhenAvailable() {
            // Given
            Set<String> cachedIds = Set.of("doc1", "doc2");
            when(authCacheService.getCachedAuthorizedDocIds("alice")).thenReturn(cachedIds);

            // When / Then
            assertThat(authorizationService.canUserViewDocument("alice", "doc1")).isTrue();
            assertThat(authorizationService.canUserViewDocument("alice", "doc3")).isFalse();
            verify(openFgaClient, never()).check(anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("should call OpenFGA directly on cache miss")
        void shouldCallOpenFgaOnCacheMiss() {
            // Given
            when(authCacheService.getCachedAuthorizedDocIds("alice")).thenReturn(null);
            when(openFgaClient.check("user:alice", "can_view", "document:doc1")).thenReturn(true);
            when(openFgaClient.check("user:alice", "can_view", "document:doc2")).thenReturn(false);

            // When / Then
            assertThat(authorizationService.canUserViewDocument("alice", "doc1")).isTrue();
            assertThat(authorizationService.canUserViewDocument("alice", "doc2")).isFalse();
        }
    }

    // ═══════════════════════════════════════════════════════════
    // grantPermission / revokePermission
    // ═══════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Permission Mutations")
    class PermissionMutations {

        @Test
        @DisplayName("grantPermission should write tuple and invalidate cache")
        void grantShouldWriteAndInvalidate() {
            // When
            authorizationService.grantPermission("user:alice", "viewer", "document:doc1");

            // Then
            verify(openFgaClient).writeTuple("user:alice", "viewer", "document:doc1");
            verify(authCacheService).invalidateUser("alice");
        }

        @Test
        @DisplayName("revokePermission should delete tuple and invalidate cache")
        void revokeShouldDeleteAndInvalidate() {
            // When
            authorizationService.revokePermission("user:bob", "editor", "document:doc2");

            // Then
            verify(openFgaClient).deleteTuple("user:bob", "editor", "document:doc2");
            verify(authCacheService).invalidateUser("bob");
        }

        @Test
        @DisplayName("grantPermission for group should not invalidate user cache")
        void grantGroupShouldNotInvalidateUserCache() {
            // When
            authorizationService.grantPermission("group:engineering#member", "viewer", "document:doc1");

            // Then
            verify(openFgaClient).writeTuple("group:engineering#member", "viewer", "document:doc1");
            verify(authCacheService, never()).invalidateUser(anyString());
        }
    }
}

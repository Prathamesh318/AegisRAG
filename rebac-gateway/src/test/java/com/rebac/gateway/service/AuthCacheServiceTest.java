package com.rebac.gateway.service;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthCacheService Tests")
class AuthCacheServiceTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    private AuthCacheService authCacheService;

    @BeforeEach
    void setup() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        authCacheService = new AuthCacheService(redisTemplate);
        // Use reflection to set the fields that would normally be injected by @Value
        try {
            var ttlField = AuthCacheService.class.getDeclaredField("cacheTtlSeconds");
            ttlField.setAccessible(true);
            ttlField.set(authCacheService, 300L);

            var prefixField = AuthCacheService.class.getDeclaredField("keyPrefix");
            prefixField.setAccessible(true);
            prefixField.set(authCacheService, "auth:v1:");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("should return null on cache miss")
    void shouldReturnNullOnCacheMiss() {
        when(valueOperations.get("auth:v1:alice:viewer:document")).thenReturn(null);

        Set<String> result = authCacheService.getCachedAuthorizedDocIds("alice");

        assertThat(result).isNull();
    }

    @Test
    @DisplayName("should return cached set on cache hit")
    void shouldReturnCachedSetOnHit() {
        Set<String> cached = new HashSet<>(Set.of("doc1", "doc2"));
        when(valueOperations.get("auth:v1:alice:viewer:document")).thenReturn(cached);

        Set<String> result = authCacheService.getCachedAuthorizedDocIds("alice");

        assertThat(result).containsExactlyInAnyOrder("doc1", "doc2");
    }

    @Test
    @DisplayName("should cache document IDs with TTL")
    void shouldCacheWithTtl() {
        Set<String> docIds = Set.of("doc1", "doc2", "doc3");

        authCacheService.cacheAuthorizedDocIds("alice", docIds);

        verify(valueOperations).set(
                eq("auth:v1:alice:viewer:document"),
                eq(docIds),
                eq(300L),
                any());
    }

    @Test
    @DisplayName("should invalidate user cache")
    void shouldInvalidateUserCache() {
        when(redisTemplate.delete(anyString())).thenReturn(true);

        authCacheService.invalidateUser("alice");

        verify(redisTemplate).delete("auth:v1:alice:viewer:document");
    }

    @Test
    @DisplayName("should handle Redis errors gracefully")
    void shouldHandleRedisErrorsGracefully() {
        when(valueOperations.get(anyString())).thenThrow(new RuntimeException("Redis down"));

        Set<String> result = authCacheService.getCachedAuthorizedDocIds("alice");

        assertThat(result).isNull(); // Fails open
    }
}

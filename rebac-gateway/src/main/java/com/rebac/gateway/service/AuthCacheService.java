package com.rebac.gateway.service;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Redis-backed cache for authorization decisions.
 *
 * <p>Caches the set of document IDs a user is authorized to view,
 * avoiding repeated calls to OpenFGA's ListObjects API.
 *
 * <p>Key pattern: {@code auth:v1:{userId}:viewer:document}
 * <p>TTL: configurable (default 300 seconds)
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuthCacheService {

    private final RedisTemplate<String, Object> redisTemplate;

    @Value("${app.auth-cache.ttl-seconds:300}")
    private long cacheTtlSeconds;

    @Value("${app.auth-cache.key-prefix:auth:v1:}")
    private String keyPrefix;

    // ═══════════════════════════════════════════════════════════
    // CACHE OPERATIONS
    // ═══════════════════════════════════════════════════════════

    /**
     * Get cached authorized document IDs for a user.
     *
     * @param userId the user ID
     * @return the cached set of document IDs, or null if not cached
     */
    @SuppressWarnings("unchecked")
    public Set<String> getCachedAuthorizedDocIds(String userId) {
        String key = buildKey(userId);
        try {
            Object cached = redisTemplate.opsForValue().get(key);
            if (cached instanceof Set) {
                log.debug("Auth cache HIT for user={}", userId);
                return (Set<String>) cached;
            }
            if (cached instanceof java.util.Collection) {
                log.debug("Auth cache HIT for user={}", userId);
                return new HashSet<>((java.util.Collection<String>) cached);
            }
            log.debug("Auth cache MISS for user={}", userId);
            return null;
        } catch (Exception e) {
            log.warn("Auth cache read error for user={}: {}", userId, e.getMessage());
            return null;
        }
    }

    /**
     * Cache the authorized document IDs for a user.
     *
     * @param userId          the user ID
     * @param authorizedDocIds the set of authorized document IDs
     */
    public void cacheAuthorizedDocIds(String userId, Set<String> authorizedDocIds) {
        String key = buildKey(userId);
        try {
            redisTemplate.opsForValue().set(key, authorizedDocIds, cacheTtlSeconds, TimeUnit.SECONDS);
            log.debug("Auth cache SET for user={}, docCount={}, ttl={}s",
                    userId, authorizedDocIds.size(), cacheTtlSeconds);
        } catch (Exception e) {
            log.warn("Auth cache write error for user={}: {}", userId, e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════
    // INVALIDATION
    // ═══════════════════════════════════════════════════════════

    /**
     * Invalidate all cached authorization decisions for a specific user.
     * Called when a user's permissions change (group membership, direct grant/revoke).
     *
     * @param userId the user ID whose cache should be invalidated
     */
    public void invalidateUser(String userId) {
        String key = buildKey(userId);
        try {
            Boolean deleted = redisTemplate.delete(key);
            log.info("Auth cache INVALIDATED for user={}, existed={}", userId, deleted);
        } catch (Exception e) {
            log.warn("Auth cache invalidation error for user={}: {}", userId, e.getMessage());
        }
    }

    /**
     * Invalidate cached authorization decisions for multiple users.
     * Used when a group's permissions change (affecting all group members).
     *
     * @param userIds the set of user IDs to invalidate
     */
    public void invalidateUsers(Set<String> userIds) {
        for (String userId : userIds) {
            invalidateUser(userId);
        }
        log.info("Auth cache INVALIDATED for {} users", userIds.size());
    }

    /**
     * Invalidate ALL cached authorization decisions.
     * Nuclear option — used when the authorization model changes.
     */
    public void invalidateAll() {
        try {
            Set<String> keys = redisTemplate.keys(keyPrefix + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
                log.info("Auth cache INVALIDATED ALL — {} entries cleared", keys.size());
            }
        } catch (Exception e) {
            log.warn("Auth cache invalidateAll error: {}", e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════

    private String buildKey(String userId) {
        return keyPrefix + userId + ":viewer:document";
    }
}

package com.rebac.gateway.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Custom health endpoint that checks connectivity to all dependent services.
 * Supplements Spring Boot Actuator's built-in /actuator/health.
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class HealthController {

    private final RedisConnectionFactory redisConnectionFactory;

    @Value("${app.rag-engine.base-url:http://localhost:8000}")
    private String ragEngineBaseUrl;

    @GetMapping("/api/v1/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", "rebac-gateway");
        result.put("status", "UP");

        Map<String, String> checks = new LinkedHashMap<>();

        // Redis check
        try {
            redisConnectionFactory.getConnection().ping();
            checks.put("redis", "UP");
        } catch (Exception e) {
            checks.put("redis", "DOWN: " + e.getMessage());
            result.put("status", "DEGRADED");
        }

        // rag-engine check
        try {
            WebClient client = WebClient.create(ragEngineBaseUrl);
            client.get().uri("/health").retrieve().toBodilessEntity().block();
            checks.put("rag-engine", "UP");
        } catch (Exception e) {
            checks.put("rag-engine", "DOWN: " + e.getMessage());
            result.put("status", "DEGRADED");
        }

        result.put("checks", checks);
        return ResponseEntity.ok(result);
    }
}

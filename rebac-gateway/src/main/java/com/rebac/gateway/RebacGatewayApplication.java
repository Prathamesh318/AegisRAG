package com.rebac.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Entry point for the ReBAC Gateway — the Spring Boot API Gateway for the
 * ReBAC-Secured Enterprise RAG System.
 *
 * <p>This service handles:
 * <ul>
 *   <li>Public REST API (all /api/v1/* endpoints)</li>
 *   <li>Authentication (OAuth2/OIDC via Keycloak)</li>
 *   <li>Authorization (OpenFGA ReBAC + Redis cache)</li>
 *   <li>User/Group/Document/Session management (JPA + PostgreSQL)</li>
 *   <li>Permission sync webhooks</li>
 *   <li>Audit logging (append-only)</li>
 *   <li>Observability (Micrometer + OTel → Prometheus/Jaeger)</li>
 * </ul>
 *
 * <p>LLM/RAG operations are delegated to the Python {@code rag-engine} service
 * via internal REST calls.
 */
@SpringBootApplication
@EnableAsync
public class RebacGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(RebacGatewayApplication.class, args);
    }
}

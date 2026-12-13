# ReBAC-Secured Enterprise RAG System

> Production-grade Retrieval-Augmented Generation with Relationship-Based Access Control

A **hybrid Spring Boot + Python** microservice architecture that combines enterprise-grade authentication/authorization with state-of-the-art LLM orchestration.

## Architecture

```
┌─────────────────────────────────────────────────────────────────┐
│                        Client Layer                             │
│                   Web App / Chat UI / API                       │
└────────────────────────┬────────────────────────────────────────┘
                         │
┌────────────────────────▼────────────────────────────────────────┐
│              rebac-gateway (Spring Boot 3.3 / Java 21)          │
│  ┌──────────┐  ┌──────────┐  ┌────────────┐  ┌──────────────┐  │
│  │ Security │  │ AuthZ    │  │ Session    │  │ Audit       │  │
│  │ (OAuth2) │  │ (OpenFGA)│  │ (JPA)      │  │ (Append-Only)│  │
│  └──────────┘  └──────────┘  └────────────┘  └──────────────┘  │
│  Port: 8080 │ PostgreSQL │ Redis │ OpenFGA │ RabbitMQ          │
└────────────────────────┬────────────────────────────────────────┘
                         │ REST (pre-authorized)
┌────────────────────────▼────────────────────────────────────────┐
│              rag-engine (FastAPI / Python 3.12)                  │
│  ┌───────────┐  ┌──────────┐  ┌────────────┐  ┌────────────┐  │
│  │ LangGraph │  │ Hybrid   │  │ Guardrails │  │ Ingestion  │  │
│  │ Agent     │  │ Retriever│  │ (PII/Inj.) │  │ Pipeline   │  │
│  └───────────┘  └──────────┘  └────────────┘  └────────────┘  │
│  Port: 8000 │ Milvus │ Elasticsearch │ Neo4j │ OpenAI          │
└─────────────────────────────────────────────────────────────────┘
```

## Quick Start

### Prerequisites
- Docker & Docker Compose
- Java 21+ (for local Spring Boot development)
- Python 3.12+ (for local Python development)
- Maven 3.9+

### 1. Clone & Configure
```bash
cp .env.example .env
# Edit .env with your API keys (OPENAI_API_KEY, COHERE_API_KEY)
```

### 2. Start All Services
```bash
# Start everything (infrastructure + applications)
make dev

# Or start infrastructure only (for local development)
make dev-infra
```

### 3. Run Locally (Development)
```bash
# Terminal 1: Spring Boot Gateway
make gateway-run

# Terminal 2: Python RAG Engine
make engine-run
```

### 4. Verify
```bash
make health
```

## Service Ports

| Service | Port | URL |
|:---|:---|:---|
| **Spring Boot Gateway** | 8080 | http://localhost:8080 |
| **Python RAG Engine** | 8000 | http://localhost:8000 |
| **Keycloak** | 8443 | http://localhost:8443 |
| **OpenFGA Playground** | 3001 | http://localhost:3001 |
| **Grafana** | 3000 | http://localhost:3000 |
| **Jaeger** | 16686 | http://localhost:16686 |
| **Prometheus** | 9090 | http://localhost:9090 |
| **RabbitMQ Management** | 15672 | http://localhost:15672 |
| **Neo4j Browser** | 7474 | http://localhost:7474 |

## API Endpoints

All public endpoints are served by the Spring Boot gateway on port **8080**:

| Endpoint | Method | Description |
|:---|:---|:---|
| `/api/v1/query` | POST | Submit a natural language query |
| `/api/v1/sessions` | POST | Create a conversation session |
| `/api/v1/sessions/{id}/history` | GET | Get conversation history |
| `/api/v1/documents` | POST | Trigger document ingestion |
| `/api/v1/documents/{id}/permissions` | GET | View document permissions |
| `/api/v1/admin/sources` | CRUD | Manage data source connections |
| `/api/v1/webhooks/permissions` | POST | Permission change webhook |
| `/api/v1/health` | GET | System health check |
| `/actuator/health` | GET | Spring Boot Actuator health |
| `/actuator/prometheus` | GET | Prometheus metrics |

## Testing

```bash
# Spring Boot unit tests
make gateway-test

# Python unit tests
make engine-test

# End-to-end tests
make test-e2e

# RAGAS evaluation
make eval
```

## Documentation

- [Design Document](design.md) — Full architecture design
- [API Reference](docs/api.md) — API contracts (coming soon)
- [Deployment Guide](docs/deployment.md) — Production deployment (coming soon)

# ============================================================
# ReBAC-Secured Enterprise RAG System — Makefile
# Hybrid Architecture: Spring Boot (rebac-gateway) + Python (rag-engine)
# ============================================================

.PHONY: help dev down restart logs build test lint seed clean

# ── Default ──────────────────────────────────────────────────
help: ## Show this help
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | \
		awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-18s\033[0m %s\n", $$1, $$2}'

# ══════════════════════════════════════════════════════════════
# DOCKER COMPOSE
# ══════════════════════════════════════════════════════════════

dev: ## Start all services (infra + apps)
	docker compose up -d

dev-infra: ## Start infrastructure only (no app services)
	docker compose up -d postgres redis milvus-etcd milvus-minio milvus \
		elasticsearch neo4j openfga-migrate openfga rabbitmq keycloak \
		prometheus grafana jaeger

down: ## Stop all services
	docker compose down

restart: ## Restart all services
	docker compose restart

logs: ## Tail logs for all services
	docker compose logs -f

logs-gateway: ## Tail Spring Boot gateway logs
	docker compose logs -f rebac-gateway

logs-engine: ## Tail Python rag-engine logs
	docker compose logs -f rag-engine

# ══════════════════════════════════════════════════════════════
# BUILD
# ══════════════════════════════════════════════════════════════

build: ## Build both application containers
	docker compose build rebac-gateway rag-engine

build-gateway: ## Build Spring Boot gateway
	docker compose build rebac-gateway

build-engine: ## Build Python rag-engine
	docker compose build rag-engine

# ══════════════════════════════════════════════════════════════
# SPRING BOOT (rebac-gateway)
# ══════════════════════════════════════════════════════════════

gateway-run: ## Run Spring Boot locally (outside Docker)
	cd rebac-gateway && mvn spring-boot:run -Dspring-boot.run.profiles=dev

gateway-test: ## Run Spring Boot tests
	cd rebac-gateway && mvn test

gateway-verify: ## Run Spring Boot integration tests
	cd rebac-gateway && mvn verify -Pintegration-test

gateway-package: ## Package Spring Boot JAR
	cd rebac-gateway && mvn package -DskipTests

# ══════════════════════════════════════════════════════════════
# PYTHON (rag-engine)
# ══════════════════════════════════════════════════════════════

engine-run: ## Run Python rag-engine locally (outside Docker)
	cd rag-engine && uvicorn src.api.main:app --host 0.0.0.0 --port 8000 --reload

engine-test: ## Run Python tests
	cd rag-engine && pytest tests/ -v --cov=src --cov-report=html

engine-lint: ## Lint Python code
	cd rag-engine && ruff check src/ && black --check src/

engine-install: ## Install Python dependencies
	cd rag-engine && pip install -e ".[dev]"

# ══════════════════════════════════════════════════════════════
# DATA & TESTING
# ══════════════════════════════════════════════════════════════

seed: ## Seed OpenFGA with test authorization data
	python scripts/seed_openfga.py

test-e2e: ## Run end-to-end tests
	pytest tests/e2e/ -v --timeout=300

eval: ## Run RAGAS evaluation suite
	python scripts/run_eval.py

# ══════════════════════════════════════════════════════════════
# UTILITIES
# ══════════════════════════════════════════════════════════════

clean: ## Remove volumes and cached data
	docker compose down -v
	cd rebac-gateway && mvn clean 2>/dev/null || true
	find rag-engine -type d -name __pycache__ -exec rm -rf {} + 2>/dev/null || true

status: ## Show service status
	docker compose ps

health: ## Check health of all services
	@echo "=== Spring Boot Gateway ==="
	@curl -s http://localhost:8080/actuator/health | python -m json.tool 2>/dev/null || echo "DOWN"
	@echo "\n=== Python RAG Engine ==="
	@curl -s http://localhost:8000/health | python -m json.tool 2>/dev/null || echo "DOWN"
	@echo "\n=== OpenFGA ==="
	@curl -s http://localhost:8082/healthz 2>/dev/null || echo "DOWN"

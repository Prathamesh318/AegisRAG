"""Unit tests for the RAG Engine FastAPI endpoints and guardrails."""

from unittest.mock import patch

from fastapi.testclient import TestClient

from src.api.main import app


def test_health_endpoint_returns_structure() -> None:
    """Ensure /health returns expected keys even when stores are offline."""
    with TestClient(app) as client:
        response = client.get("/health")
    assert response.status_code == 200
    body = response.json()
    assert body["service"] == "rag-engine"
    assert body["status"] in {"UP", "DEGRADED"}
    assert "milvus" in body["checks"]
    assert "elasticsearch" in body["checks"]


def test_internal_query_endpoint() -> None:
    """Ensure /internal/query accepts pre-authorized requests."""
    with patch("src.api.main.IngestionWorker.start"):
        with TestClient(app) as client:
            response = client.post(
                "/internal/query",
                json={
                    "user_id": "alice",
                    "query": "What is the architecture?",
                    "authorized_doc_ids": ["doc-1", "doc-2"],
                },
            )
    assert response.status_code == 200
    body = response.json()
    assert "trace_id" in body
    assert "answer" in body
    assert body["retrieval_strategy"] == "auto"


def test_internal_ingest_endpoint() -> None:
    """Ensure /internal/ingest accepts ingestion requests."""
    with patch("src.api.main.IngestionWorker.start"):
        with TestClient(app) as client:
            response = client.post(
                "/internal/ingest",
                json={
                    "document_id": "doc-1",
                    "source_id": "src-1",
                    "title": "Test Doc",
                    "file_path": "/tmp/test.pdf",
                },
            )
    assert response.status_code == 200
    body = response.json()
    assert body["document_id"] == "doc-1"
    assert body["status"] == "accepted"


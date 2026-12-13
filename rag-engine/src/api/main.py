"""
RAG Engine — Internal FastAPI Application

This is an internal-only service that handles LLM/RAG operations.
It is NOT exposed to the public internet; only the Spring Boot
rebac-gateway calls these endpoints with pre-authorized data.

Responsibilities:
- LLM orchestration (LangGraph agent)
- Hybrid retrieval (Milvus + Elasticsearch + Neo4j)
- Document ingestion (extraction, chunking, embedding)
- Guardrails (PII detection, prompt injection, faithfulness)
- Re-ranking and citation generation
- RAGAS evaluation
"""

import asyncio
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from prometheus_client import make_asgi_app

from src.api.config import get_settings
from src.db.elasticsearch_client import close_elasticsearch, init_elasticsearch
from src.db.milvus_client import close_milvus, init_milvus
from src.db.neo4j_client import close_neo4j, init_neo4j
from src.ingestion.worker import IngestionWorker
from src.observability.tracing import init_tracing

logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI):
    """Manage application startup and shutdown."""
    settings = get_settings()
    logger.info("RAG Engine starting up...")
    logger.info(f"Environment: {settings.environment}")

    app.state.settings = settings

    for name, init_fn in (
        ("Milvus", init_milvus),
        ("Elasticsearch", init_elasticsearch),
        ("Neo4j", init_neo4j),
    ):
        try:
            await init_fn()
        except Exception as e:
            logger.warning(f"{name} initialization deferred: {e}")

    worker = IngestionWorker(loop=asyncio.get_running_loop())
    try:
        worker.start()
        app.state.ingestion_worker = worker
    except Exception as e:
        logger.warning(f"Ingestion worker failed to start: {e}")
        app.state.ingestion_worker = None

    yield

    # Cleanup on shutdown
    logger.info("RAG Engine shutting down...")
    if getattr(app.state, "ingestion_worker", None) is not None:
        try:
            app.state.ingestion_worker.stop()
        except Exception as e:
            logger.warning(f"Ingestion worker shutdown error: {e}")

    for close_fn in (close_milvus, close_elasticsearch, close_neo4j):
        try:
            await close_fn()
        except Exception as e:
            logger.warning(f"Store close error: {e}")


def create_app() -> FastAPI:
    """Create and configure the FastAPI application."""
    settings = get_settings()

    app = FastAPI(
        title="RAG Engine (Internal)",
        description="Internal LLM/RAG service for the ReBAC-Secured Enterprise RAG System",
        version="0.1.0",
        docs_url="/docs" if settings.environment == "development" else None,
        redoc_url=None,
        lifespan=lifespan,
    )

    # CORS — only needed for internal communication
    app.add_middleware(
        CORSMiddleware,
        allow_origins=["*"],  # Internal service — secured by network policy
        allow_methods=["*"],
        allow_headers=["*"],
    )

    # Register routers
    from src.api.routers.health import router as health_router
    from src.api.routers.internal_query import router as query_router
    from src.api.routers.internal_ingest import router as ingest_router

    app.include_router(health_router, tags=["Health"])
    app.include_router(query_router, prefix="/internal", tags=["Query"])
    app.include_router(ingest_router, prefix="/internal", tags=["Ingestion"])
    app.mount("/metrics", make_asgi_app())

    init_tracing(app)

    return app


app = create_app()

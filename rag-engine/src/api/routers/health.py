"""Health check endpoint for the RAG Engine service."""

from fastapi import APIRouter

from src.api.config import get_settings

router = APIRouter()


@router.get("/health")
async def health_check():
    """
    Basic health check endpoint.
    Returns service status and connectivity to dependent stores.
    """
    settings = get_settings()
    checks = {}

    # Milvus check
    try:
        from pymilvus import connections
        connections.connect(
            alias="health",
            host=settings.milvus_host,
            port=str(settings.milvus_port),
            timeout=3,
        )
        connections.disconnect(alias="health")
        checks["milvus"] = "UP"
    except Exception as e:
        checks["milvus"] = f"DOWN: {str(e)}"

    # Elasticsearch check
    try:
        from elasticsearch import Elasticsearch
        es = Elasticsearch(settings.elasticsearch_url, request_timeout=3)
        es.cluster.health()
        checks["elasticsearch"] = "UP"
    except Exception as e:
        checks["elasticsearch"] = f"DOWN: {str(e)}"

    # Determine overall status
    all_up = all(v == "UP" for v in checks.values())

    return {
        "service": "rag-engine",
        "status": "UP" if all_up else "DEGRADED",
        "checks": checks,
    }

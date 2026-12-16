"""
Internal ingestion endpoint — called by the Spring Boot rebac-gateway.

Accepts ingestion requests (document metadata + processing instructions)
and triggers the Python ingestion pipeline.
"""

import logging
import os
from typing import Optional

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel

from src.db import elasticsearch_client, milvus_client, neo4j_client
from src.ingestion.pipeline import ingest_document

logger = logging.getLogger(__name__)
router = APIRouter()


class IngestionRequest(BaseModel):
    """Request from Spring Boot gateway to ingest a document."""
    document_id: str
    source_id: str = ""
    title: str
    file_path: str = ""
    mime_type: Optional[str] = None
    source_document_id: Optional[str] = None
    content: Optional[str] = None


class IngestionResponse(BaseModel):
    document_id: str
    status: str
    message: str
    chunk_count: int = 0


@router.post("/ingest", response_model=IngestionResponse)
async def handle_internal_ingest(request: IngestionRequest):
    """
    Process a document ingestion request synchronously (when inline content or
    a readable file path is supplied).
    """
    logger.info(
        "Ingestion request received: document_id=%s, title=%s",
        request.document_id,
        request.title,
    )

    has_content = bool(request.content and request.content.strip())
    has_file = bool(request.file_path and os.path.exists(request.file_path))

    if not has_content and not has_file:
        return IngestionResponse(
            document_id=request.document_id,
            status="accepted",
            message="Ingestion request accepted (no readable file or inline content present).",
            chunk_count=0,
        )

    try:
        chunk_count = await ingest_document(
            document_id=request.document_id,
            title=request.title,
            file_path=request.file_path,
            mime_type=request.mime_type,
            source_id=request.source_id,
            content=request.content,
        )
    except Exception as exc:
        logger.error("Ingestion failed for document_id=%s: %s", request.document_id, exc)
        raise HTTPException(status_code=500, detail=str(exc))

    return IngestionResponse(
        document_id=request.document_id,
        status="indexed",
        message=f"Indexed {chunk_count} chunk(s) into Milvus, Elasticsearch, and Neo4j.",
        chunk_count=chunk_count,
    )


@router.get("/documents/{document_id}/chunks")
async def get_document_chunks(document_id: str):
    """Fetch ordered chunks for a document from Elasticsearch (used for document preview fallback)."""
    try:
        chunks = await elasticsearch_client.get_document_chunks(document_id)
    except Exception as exc:
        logger.warning("Failed to fetch chunks for %s: %s", document_id, exc)
        chunks = []
    return {"document_id": document_id, "chunks": chunks}


@router.delete("/documents/{document_id}")
async def delete_document_chunks(document_id: str):
    """Purge all chunks and graph data for a document across Milvus, Elasticsearch, and Neo4j."""
    results = {}
    for store_name, fn in (
        ("milvus", lambda: milvus_client.delete_by_document_id(document_id)),
        ("elasticsearch", lambda: elasticsearch_client.delete_by_document_id(document_id)),
        ("neo4j", lambda: neo4j_client.delete_by_document_id(document_id)),
    ):
        try:
            await fn()
            results[store_name] = "deleted"
        except Exception as exc:
            logger.warning("Delete skipped/failed in %s for %s: %s", store_name, document_id, exc)
            results[store_name] = f"skipped: {exc}"

    return {"document_id": document_id, "status": "deleted", "stores": results}

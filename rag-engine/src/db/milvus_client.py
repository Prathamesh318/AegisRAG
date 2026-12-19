"""
Milvus Client — Vector Store

Connection management, collection creation, and search operations
for the RAG Engine. Adapted from the original src/db/milvus_client.py
for the rag-engine microservice.
"""

import asyncio
import logging
from typing import Any, Optional

from pymilvus import (
    Collection,
    CollectionSchema,
    DataType,
    FieldSchema,
    MilvusClient,
    connections,
    utility,
)

from src.api.config import get_settings

logger = logging.getLogger(__name__)

_milvus_client: Optional[MilvusClient] = None
_collection: Optional[Collection] = None

# ── Schema Constants ─────────────────────────────────────────
EMBEDDING_DIM = 3072  # OpenAI text-embedding-3-large


async def init_milvus() -> None:
    """Initialize the Milvus connection and ensure the collection exists."""
    global _milvus_client, _collection
    settings = get_settings()

    try:
        connections.connect(
            alias="default",
            host=settings.milvus_host,
            port=settings.milvus_port,
        )

        collection_name = settings.milvus_collection

        if not utility.has_collection(collection_name):
            fields = [
                FieldSchema(name="chunk_id", dtype=DataType.VARCHAR, is_primary=True, max_length=255),
                FieldSchema(name="document_id", dtype=DataType.VARCHAR, max_length=255),
                FieldSchema(name="content", dtype=DataType.VARCHAR, max_length=65535),
                FieldSchema(name="chunk_index", dtype=DataType.INT64),
                FieldSchema(name="token_count", dtype=DataType.INT64),
                FieldSchema(name="embedding", dtype=DataType.FLOAT_VECTOR, dim=EMBEDDING_DIM),
            ]
            schema = CollectionSchema(fields, description="RAG document chunks")
            _collection = Collection(name=collection_name, schema=schema)

            # Create HNSW index for fast ANN search
            _collection.create_index(
                field_name="embedding",
                index_params={
                    "metric_type": "COSINE",
                    "index_type": "HNSW",
                    "params": {"M": 16, "efConstruction": 256},
                },
            )
            logger.info(f"Created Milvus collection: {collection_name}")
        else:
            _collection = Collection(name=collection_name)

        _collection.load()
        logger.info(f"Milvus initialized: collection={collection_name}")

    except Exception as e:
        logger.error(f"Milvus initialization failed: {e}")
        raise


async def close_milvus() -> None:
    """Close the Milvus connection."""
    try:
        connections.disconnect("default")
        logger.info("Milvus connection closed")
    except Exception as e:
        logger.warning(f"Milvus close error: {e}")


async def vector_search(
    query_embedding: list[float],
    authorized_doc_ids: set[str],
    top_k: int = 20,
) -> list[dict[str, Any]]:
    """
    Perform vector similarity search filtered by authorized document IDs.

    Args:
        query_embedding: The query vector (3072-dim for text-embedding-3-large).
        authorized_doc_ids: Set of document IDs the user is authorized to view.
        top_k: Number of top results to return.

    Returns:
        List of matching chunks with scores.
    """
    if _collection is None:
        raise RuntimeError("Milvus not initialized. Call init_milvus() first.")

    if not authorized_doc_ids:
        return []

    # Build filter expression for authorized documents
    doc_id_list = ", ".join(f'"{did}"' for did in authorized_doc_ids)
    filter_expr = f"document_id in [{doc_id_list}]"

    search_params = {"metric_type": "COSINE", "params": {"ef": 128}}

    def _run_search():
        return _collection.search(
            data=[query_embedding],
            anns_field="embedding",
            param=search_params,
            limit=top_k,
            expr=filter_expr,
            output_fields=["chunk_id", "document_id", "content", "chunk_index", "token_count"],
            timeout=5.0,
        )

    results = await asyncio.wait_for(asyncio.to_thread(_run_search), timeout=6.0)

    hits = []
    for result in results[0]:
        hits.append({
            "chunk_id": result.entity.get("chunk_id"),
            "document_id": result.entity.get("document_id"),
            "content": result.entity.get("content"),
            "chunk_index": result.entity.get("chunk_index"),
            "token_count": result.entity.get("token_count"),
            "score": result.distance,
        })

    logger.debug(f"Vector search returned {len(hits)} results (top_k={top_k})")
    return hits


async def insert_chunks(chunks: list[dict[str, Any]]) -> int:
    """
    Insert document chunks into Milvus.

    Args:
        chunks: List of chunk dicts with keys: chunk_id, document_id,
                content, chunk_index, token_count, embedding.

    Returns:
        Number of chunks inserted.
    """
    if _collection is None:
        raise RuntimeError("Milvus not initialized. Call init_milvus() first.")

    data = [
        [c["chunk_id"] for c in chunks],
        [c["document_id"] for c in chunks],
        [c["content"] for c in chunks],
        [c["chunk_index"] for c in chunks],
        [c["token_count"] for c in chunks],
        [c["embedding"] for c in chunks],
    ]

    _collection.insert(data)
    _collection.flush()

    logger.info(f"Inserted {len(chunks)} chunks into Milvus")
    return len(chunks)


async def delete_by_document_id(document_id: str) -> None:
    """Delete all chunks for a document from Milvus."""
    if _collection is None:
        raise RuntimeError("Milvus not initialized. Call init_milvus() first.")

    _collection.delete(expr=f'document_id == "{document_id}"')
    logger.info(f"Deleted chunks for document_id={document_id} from Milvus")

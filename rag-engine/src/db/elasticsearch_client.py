"""
Elasticsearch Client — Lexical Index

BM25 keyword search with document-level authorization filtering.
"""

import logging
from typing import Any, Optional

from elasticsearch import AsyncElasticsearch

from src.api.config import get_settings

logger = logging.getLogger(__name__)

_es_client: Optional[AsyncElasticsearch] = None

# ── Index Mapping ────────────────────────────────────────────
INDEX_MAPPING = {
    "settings": {
        "number_of_shards": 1,
        "number_of_replicas": 0,
        "analysis": {
            "analyzer": {
                "rag_analyzer": {
                    "type": "custom",
                    "tokenizer": "standard",
                    "filter": ["lowercase", "stop", "snowball"],
                }
            }
        },
    },
    "mappings": {
        "properties": {
            "chunk_id": {"type": "keyword"},
            "document_id": {"type": "keyword"},
            "content": {"type": "text", "analyzer": "rag_analyzer"},
            "title": {"type": "text", "analyzer": "rag_analyzer"},
            "chunk_index": {"type": "integer"},
            "token_count": {"type": "integer"},
            "source_id": {"type": "keyword"},
            "file_path": {"type": "keyword"},
            "author": {"type": "keyword"},
            "created_at": {"type": "date"},
            "metadata": {"type": "object", "enabled": False},
        }
    },
}


async def init_elasticsearch() -> None:
    """Initialize the Elasticsearch client and ensure the index exists."""
    global _es_client
    settings = get_settings()

    try:
        _es_client = AsyncElasticsearch(
            settings.elasticsearch_url,
            request_timeout=10,
            max_retries=3,
            retry_on_timeout=True,
        )

        # Verify connectivity
        info = await _es_client.info()
        logger.info(f"Elasticsearch connected: version={info['version']['number']}")

        # Create index if it doesn't exist (ignore race across concurrent workers)
        index_name = settings.elasticsearch_index
        if not await _es_client.indices.exists(index=index_name):
            try:
                await _es_client.indices.create(index=index_name, body=INDEX_MAPPING)
                logger.info(f"Created Elasticsearch index: {index_name}")
            except Exception as create_err:
                if "resource_already_exists_exception" not in str(create_err):
                    raise

    except Exception as e:
        logger.error(f"Elasticsearch initialization failed: {e}")
        raise


async def close_elasticsearch() -> None:
    """Close the Elasticsearch client."""
    global _es_client
    if _es_client:
        await _es_client.close()
        logger.info("Elasticsearch connection closed")


async def lexical_search(
    query: str,
    authorized_doc_ids: set[str],
    top_k: int = 20,
) -> list[dict[str, Any]]:
    """
    Perform BM25 lexical search filtered by authorized document IDs.

    Args:
        query: The search query string.
        authorized_doc_ids: Set of document IDs the user is authorized to view.
        top_k: Number of top results to return.

    Returns:
        List of matching chunks with BM25 scores.
    """
    if _es_client is None:
        raise RuntimeError("Elasticsearch not initialized.")

    if not authorized_doc_ids:
        return []

    settings = get_settings()
    index_name = settings.elasticsearch_index

    body = {
        "query": {
            "bool": {
                "must": {
                    "multi_match": {
                        "query": query,
                        "fields": ["content^2", "title^3"],
                        "type": "best_fields",
                        "fuzziness": "AUTO",
                    }
                },
                "filter": {
                    "terms": {"document_id": list(authorized_doc_ids)}
                },
            }
        },
        "size": top_k,
        "_source": ["chunk_id", "document_id", "content", "title", "chunk_index", "token_count"],
    }

    response = await _es_client.search(index=index_name, body=body)

    hits = []
    for hit in response["hits"]["hits"]:
        hits.append({
            "chunk_id": hit["_source"]["chunk_id"],
            "document_id": hit["_source"]["document_id"],
            "content": hit["_source"]["content"],
            "title": hit["_source"].get("title", ""),
            "chunk_index": hit["_source"].get("chunk_index", 0),
            "token_count": hit["_source"].get("token_count", 0),
            "score": hit["_score"],
        })

    logger.debug(f"Lexical search returned {len(hits)} results (top_k={top_k})")
    return hits


async def index_chunks(chunks: list[dict[str, Any]]) -> int:
    """
    Index document chunks into Elasticsearch.

    Args:
        chunks: List of chunk dicts.

    Returns:
        Number of chunks indexed.
    """
    if _es_client is None:
        raise RuntimeError("Elasticsearch not initialized.")

    settings = get_settings()
    index_name = settings.elasticsearch_index

    actions = []
    for chunk in chunks:
        actions.append({"index": {"_index": index_name, "_id": chunk["chunk_id"]}})
        actions.append({
            "chunk_id": chunk["chunk_id"],
            "document_id": chunk["document_id"],
            "content": chunk["content"],
            "title": chunk.get("title", ""),
            "chunk_index": chunk.get("chunk_index", 0),
            "token_count": chunk.get("token_count", 0),
            "source_id": chunk.get("source_id", ""),
            "file_path": chunk.get("file_path", ""),
            "author": chunk.get("author", ""),
        })

    await _es_client.bulk(body=actions, refresh="wait_for")
    logger.info(f"Indexed {len(chunks)} chunks into Elasticsearch")
    return len(chunks)


async def get_document_chunks(document_id: str, limit: int = 100) -> list[dict[str, Any]]:
    """Fetch ordered chunks for a document from Elasticsearch (for document preview fallback)."""
    if _es_client is None:
        raise RuntimeError("Elasticsearch not initialized.")

    settings = get_settings()
    resp = await _es_client.search(
        index=settings.elasticsearch_index,
        body={
            "size": limit,
            "query": {"term": {"document_id": document_id}},
            "sort": [{"chunk_index": {"order": "asc"}}],
        },
    )
    return [
        {
            "chunk_id": hit["_source"].get("chunk_id", hit["_id"]),
            "chunk_index": hit["_source"].get("chunk_index", 0),
            "title": hit["_source"].get("title", ""),
            "content": hit["_source"].get("content", ""),
        }
        for hit in resp.get("hits", {}).get("hits", [])
    ]


async def delete_by_document_id(document_id: str) -> None:
    """Delete all chunks for a document from Elasticsearch."""
    if _es_client is None:
        raise RuntimeError("Elasticsearch not initialized.")

    settings = get_settings()
    await _es_client.delete_by_query(
        index=settings.elasticsearch_index,
        body={"query": {"term": {"document_id": document_id}}},
    )
    logger.info(f"Deleted chunks for document_id={document_id} from Elasticsearch")

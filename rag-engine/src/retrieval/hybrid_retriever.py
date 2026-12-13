"""
Hybrid Retriever — Combines vector, lexical, and graph search results
using Reciprocal Rank Fusion (RRF) and optional re-ranking.
"""

import logging
from typing import Any, Optional

from src.db.milvus_client import vector_search
from src.db.elasticsearch_client import lexical_search
from src.db.neo4j_client import graph_search

logger = logging.getLogger(__name__)

# ── RRF Constants ────────────────────────────────────────────
RRF_K = 60  # Smoothing constant for Reciprocal Rank Fusion


async def hybrid_search(
    query: str,
    query_embedding: list[float],
    authorized_doc_ids: set[str],
    strategy: str = "auto",
    max_sources: int = 5,
) -> list[dict[str, Any]]:
    """
    Execute a hybrid search across vector, lexical, and graph stores,
    merge results via RRF, and return the top chunks.

    Args:
        query: The natural language query.
        query_embedding: The query vector.
        authorized_doc_ids: Pre-authorized document IDs from Spring Boot.
        strategy: Retrieval strategy ("auto", "vector", "lexical", "graph", "hybrid").
        max_sources: Maximum number of source documents in the final result.

    Returns:
        List of merged and re-ranked chunk results.
    """
    results_by_source = {}

    # ── Determine which retrievers to run ──
    use_vector = strategy in ("auto", "vector", "hybrid")
    use_lexical = strategy in ("auto", "lexical", "hybrid")
    use_graph = strategy in ("auto", "graph", "hybrid")

    # ── Run searches in parallel (Phase 4 will use asyncio.gather) ──
    if use_vector:
        try:
            vector_results = await vector_search(query_embedding, authorized_doc_ids, top_k=20)
            results_by_source["vector"] = vector_results
        except Exception as e:
            logger.warning(f"Vector search failed: {e}")
            results_by_source["vector"] = []

    if use_lexical:
        try:
            lexical_results = await lexical_search(query, authorized_doc_ids, top_k=20)
            results_by_source["lexical"] = lexical_results
        except Exception as e:
            logger.warning(f"Lexical search failed: {e}")
            results_by_source["lexical"] = []

    if use_graph:
        try:
            graph_results = await graph_search(query, authorized_doc_ids, top_k=10)
            results_by_source["graph"] = graph_results
        except Exception as e:
            logger.warning(f"Graph search failed: {e}")
            results_by_source["graph"] = []

    # ── Merge with RRF ──
    merged = reciprocal_rank_fusion(results_by_source)

    # ── Limit by max_sources (unique documents) ──
    final = limit_by_sources(merged, max_sources)

    logger.info(
        f"Hybrid search: strategy={strategy}, "
        f"vector={len(results_by_source.get('vector', []))}, "
        f"lexical={len(results_by_source.get('lexical', []))}, "
        f"graph={len(results_by_source.get('graph', []))}, "
        f"merged={len(final)}"
    )

    return final


def reciprocal_rank_fusion(
    results_by_source: dict[str, list[dict[str, Any]]],
    k: int = RRF_K,
) -> list[dict[str, Any]]:
    """
    Merge multiple ranked lists using Reciprocal Rank Fusion.

    RRF score for a chunk = sum over sources of 1 / (k + rank)
    """
    rrf_scores: dict[str, float] = {}
    chunk_data: dict[str, dict[str, Any]] = {}

    for source_name, results in results_by_source.items():
        for rank, chunk in enumerate(results, start=1):
            chunk_id = chunk["chunk_id"]
            rrf_scores[chunk_id] = rrf_scores.get(chunk_id, 0.0) + 1.0 / (k + rank)

            # Keep the first occurrence's data (richest metadata)
            if chunk_id not in chunk_data:
                chunk_data[chunk_id] = chunk.copy()
                chunk_data[chunk_id]["sources"] = []
            chunk_data[chunk_id]["sources"].append(source_name)

    # Sort by RRF score descending
    sorted_ids = sorted(rrf_scores.keys(), key=lambda cid: rrf_scores[cid], reverse=True)

    merged = []
    for chunk_id in sorted_ids:
        entry = chunk_data[chunk_id]
        entry["rrf_score"] = rrf_scores[chunk_id]
        merged.append(entry)

    return merged


def limit_by_sources(
    chunks: list[dict[str, Any]],
    max_sources: int,
) -> list[dict[str, Any]]:
    """Limit results to chunks from at most `max_sources` unique documents."""
    seen_docs: set[str] = set()
    result: list[dict[str, Any]] = []

    for chunk in chunks:
        doc_id = chunk.get("document_id", "")
        if doc_id not in seen_docs:
            if len(seen_docs) >= max_sources:
                continue
            seen_docs.add(doc_id)
        result.append(chunk)

    return result

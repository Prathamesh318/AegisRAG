"""
Post-RRF Chunk Re-Ranker — Cohere Rerank with deterministic local cross-score fallback.
"""

import logging
import re
from typing import Any

from src.api.config import get_settings

logger = logging.getLogger(__name__)


def _tokenize(text: str) -> list[str]:
    return re.findall(r"[a-z0-9]{2,}", (text or "").lower())


def _local_cross_rerank(query: str, chunks: list[dict[str, Any]], top_n: int) -> list[dict[str, Any]]:
    """
    Deterministic re-ranker combining normalized RRF score, query term coverage,
    bigram overlap, and multi-retriever consensus.
    """
    if not chunks:
        return []

    q_tokens = _tokenize(query)
    q_set = set(q_tokens)
    q_bigrams = {f"{q_tokens[i]}_{q_tokens[i + 1]}" for i in range(len(q_tokens) - 1)}
    max_rrf = max(float(c.get("rrf_score", 0.0)) for c in chunks) or 1.0

    scored: list[dict[str, Any]] = []
    for chunk in chunks:
        entry = chunk.copy()
        text = f"{chunk.get('title', '')} {chunk.get('content', '')}"
        c_tokens = _tokenize(text)
        c_set = set(c_tokens)

        rrf_norm = float(chunk.get("rrf_score", 0.0)) / max_rrf
        term_coverage = (len(q_set & c_set) / len(q_set)) if q_set else 0.0

        if q_bigrams and len(c_tokens) > 1:
            c_bigrams = {f"{c_tokens[i]}_{c_tokens[i + 1]}" for i in range(len(c_tokens) - 1)}
            bigram_coverage = len(q_bigrams & c_bigrams) / len(q_bigrams)
        else:
            bigram_coverage = 0.0

        sources = chunk.get("sources") or []
        consensus = min(len(set(sources)), 3) / 3.0

        rerank_score = (
            0.45 * rrf_norm
            + 0.30 * term_coverage
            + 0.15 * bigram_coverage
            + 0.10 * consensus
        )
        entry["rerank_score"] = round(rerank_score, 6)
        scored.append(entry)

    scored.sort(key=lambda c: c.get("rerank_score", 0.0), reverse=True)
    return scored[:top_n]


async def rerank_chunks(
    query: str,
    chunks: list[dict[str, Any]],
    top_n: int = 15,
) -> list[dict[str, Any]]:
    """
    Re-rank RRF-merged chunks using Cohere when configured, otherwise using
    the local multi-signal cross-scorer.
    """
    if not chunks:
        return []

    settings = get_settings()
    api_key = (settings.cohere_api_key or "").strip()
    if api_key and not api_key.startswith(("your-", "sk-your-")):
        try:
            import cohere

            client = cohere.AsyncClient(api_key=api_key)
            docs = [
                f"{c.get('title', '')}\n{c.get('content', '')}"
                for c in chunks[:30]
            ]
            resp = await client.rerank(
                model=settings.cohere_rerank_model,
                query=query,
                documents=docs,
                top_n=min(top_n, len(docs)),
            )
            reranked: list[dict[str, Any]] = []
            for item in resp.results:
                entry = chunks[item.index].copy()
                entry["rerank_score"] = round(float(item.relevance_score), 6)
                reranked.append(entry)
            logger.info("Cohere rerank completed: top_n=%d", len(reranked))
            return reranked
        except Exception as e:
            logger.warning("Cohere rerank failed, falling back to local reranker: %s", e)

    return _local_cross_rerank(query, chunks, top_n=top_n)

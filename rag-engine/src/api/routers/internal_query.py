"""
Internal query endpoint — called by the Spring Boot rebac-gateway.

This endpoint receives pre-authorized queries (with authorized_doc_ids
already resolved by the gateway's AuthorizationService) and runs the
full RAG pipeline: guardrails → planning → retrieval → re-ranking →
generation → citations.
"""

import logging
import time
import uuid
from typing import Optional

from fastapi import APIRouter
from pydantic import BaseModel, Field

from src.generation.llm_gateway import generate_embedding, generate_response
from src.guardrails.guardrails import check_input_guardrails, check_output_guardrails
from src.retrieval.hybrid_retriever import hybrid_search

logger = logging.getLogger(__name__)
router = APIRouter()

SYSTEM_PROMPT = (
    "You are an enterprise RAG assistant. Answer the user's question accurately and "
    "concisely using ONLY the provided authorized context sources. Cite source numbers "
    "like [1], [2]. If the context does not contain the answer, say you do not have "
    "enough information in the authorized documents."
)


# ── Request/Response Models ──────────────────────────────────

class QueryOptions(BaseModel):
    retrieval_strategy: str = "auto"
    max_sources: int = 5
    stream: bool = False


class HistoryTurn(BaseModel):
    role: str
    content: str


class InternalQueryRequest(BaseModel):
    """Request from Spring Boot gateway with pre-authorized document IDs."""
    user_id: str
    query: str
    authorized_doc_ids: set[str] = Field(default_factory=set)
    session_id: Optional[str] = None
    options: Optional[QueryOptions] = None
    conversation_history: list[HistoryTurn] = Field(default_factory=list)


class Citation(BaseModel):
    index: int
    document_title: str
    chunk_preview: str
    document_id: str
    relevance_score: Optional[float] = None


class InternalQueryResponse(BaseModel):
    answer: str
    citations: list[Citation] = []
    trace_id: str
    latency_ms: float
    retrieval_strategy: str = "auto"


# ── Endpoint ─────────────────────────────────────────────────

@router.post("/query", response_model=InternalQueryResponse)
async def handle_internal_query(request: InternalQueryRequest):
    """
    Process a pre-authorized query through the full RAG pipeline.

    Called by Spring Boot rebac-gateway with:
    - user_id: the authenticated user
    - query: the natural language question
    - authorized_doc_ids: set of document IDs the user can access
    - session_id: optional conversation session
    - options: retrieval strategy, max sources, streaming

    Returns the generated answer with citations and performance metrics.
    """
    start_time = time.time()
    trace_id = str(uuid.uuid4())
    strategy = request.options.retrieval_strategy if request.options else "auto"
    max_sources = request.options.max_sources if request.options else 5

    logger.info(
        "Processing query for user=%s, authorized_docs=%d, trace=%s",
        request.user_id,
        len(request.authorized_doc_ids),
        trace_id,
    )

    # 1. Input guardrails
    guard_in = await check_input_guardrails(request.query)
    if not guard_in["safe"]:
        latency_ms = round((time.time() - start_time) * 1000, 2)
        return InternalQueryResponse(
            answer=f"Query blocked by input guardrails: {'; '.join(guard_in['issues'])}",
            citations=[],
            trace_id=trace_id,
            latency_ms=latency_ms,
            retrieval_strategy=strategy,
        )

    if not request.authorized_doc_ids:
        latency_ms = round((time.time() - start_time) * 1000, 2)
        return InternalQueryResponse(
            answer="You do not have access to any documents.",
            citations=[],
            trace_id=trace_id,
            latency_ms=latency_ms,
            retrieval_strategy=strategy,
        )

    # 2. Query embedding + Hybrid retrieval (strictly filtered to authorized_doc_ids)
    query_embedding = await generate_embedding(guard_in["sanitized_query"])
    chunks = await hybrid_search(
        query=guard_in["sanitized_query"],
        query_embedding=query_embedding,
        authorized_doc_ids=request.authorized_doc_ids,
        strategy=strategy,
        max_sources=max_sources,
    )

    if not chunks:
        latency_ms = round((time.time() - start_time) * 1000, 2)
        return InternalQueryResponse(
            answer=(
                f"No matching passages were found across your {len(request.authorized_doc_ids)} "
                "authorized document(s) for this query."
            ),
            citations=[],
            trace_id=trace_id,
            latency_ms=latency_ms,
            retrieval_strategy=strategy,
        )

    # 3. LLM generation + Output guardrails
    history_payload = [
        {"role": t.role, "content": t.content}
        for t in request.conversation_history
    ]
    llm_out = await generate_response(
        system_prompt=SYSTEM_PROMPT,
        user_query=guard_in["sanitized_query"],
        context_chunks=chunks,
        conversation_history=history_payload,
    )
    guard_out = await check_output_guardrails(llm_out["response"], chunks)

    citations = [
        Citation(
            index=idx,
            document_title=chunk.get("title") or chunk.get("document_id", "unknown"),
            chunk_preview=(chunk.get("content") or "")[:240],
            document_id=chunk.get("document_id", "unknown"),
            relevance_score=round(float(chunk.get("rrf_score", chunk.get("score", 0.0))), 6),
        )
        for idx, chunk in enumerate(chunks, 1)
    ]

    latency_ms = round((time.time() - start_time) * 1000, 2)
    return InternalQueryResponse(
        answer=guard_out["sanitized_response"],
        citations=citations,
        trace_id=trace_id,
        latency_ms=latency_ms,
        retrieval_strategy=strategy,
    )

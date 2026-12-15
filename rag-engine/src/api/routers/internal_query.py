"""
Internal query endpoint — called by the Spring Boot rebac-gateway.

This endpoint receives pre-authorized queries (with authorized_doc_ids
already resolved by the gateway's AuthorizationService) and runs the
full RAG pipeline: guardrails → parallel hybrid retrieval → re-ranking →
generation (sync or SSE stream) → citations & eval telemetry.
"""

import json
import logging
import time
import uuid
from typing import Any, Optional

from fastapi import APIRouter
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field

from src.generation.llm_gateway import (
    generate_embedding,
    generate_response,
    generate_response_stream,
)
from src.guardrails.guardrails import (
    check_input_guardrails,
    check_output_guardrails,
    compute_rag_eval_metrics,
    sanitize_retrieved_chunks,
)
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
    eval_scores: Optional[dict[str, Any]] = None
    guardrail_issues: list[str] = []


# ── Shared Pipeline Helper ───────────────────────────────────

def _format_sse(event: str, payload: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(payload)}\n\n"


def _build_citations(chunks: list[dict[str, Any]]) -> list[Citation]:
    return [
        Citation(
            index=idx,
            document_title=chunk.get("title") or chunk.get("document_id", "unknown"),
            chunk_preview=(chunk.get("content") or "")[:240],
            document_id=chunk.get("document_id", "unknown"),
            relevance_score=round(
                float(chunk.get("rerank_score", chunk.get("rrf_score", chunk.get("score", 0.0)))),
                6,
            ),
        )
        for idx, chunk in enumerate(chunks, 1)
    ]


async def _prepare_retrieval(
    request: InternalQueryRequest,
    trace_id: str,
    start_time: float,
) -> dict[str, Any]:
    strategy = request.options.retrieval_strategy if request.options else "auto"
    max_sources = request.options.max_sources if request.options else 5

    logger.info(
        "Processing query for user=%s, authorized_docs=%d, strategy=%s, trace=%s",
        request.user_id,
        len(request.authorized_doc_ids),
        strategy,
        trace_id,
    )

    guard_in = await check_input_guardrails(request.query)
    if not guard_in["safe"]:
        return {
            "early_answer": f"Query blocked by input guardrails: {'; '.join(guard_in['issues'])}",
            "strategy": strategy,
            "chunks": [],
            "citations": [],
            "guardrail_issues": guard_in["issues"],
            "sanitized_query": guard_in["sanitized_query"],
        }

    if not request.authorized_doc_ids:
        return {
            "early_answer": "You do not have access to any documents.",
            "strategy": strategy,
            "chunks": [],
            "citations": [],
            "guardrail_issues": guard_in["issues"],
            "sanitized_query": guard_in["sanitized_query"],
        }

    query_embedding = await generate_embedding(guard_in["sanitized_query"])
    chunks = await hybrid_search(
        query=guard_in["sanitized_query"],
        query_embedding=query_embedding,
        authorized_doc_ids=request.authorized_doc_ids,
        strategy=strategy,
        max_sources=max_sources,
    )

    if not chunks:
        return {
            "early_answer": (
                f"No matching passages were found across your {len(request.authorized_doc_ids)} "
                "authorized document(s) for this query."
            ),
            "strategy": strategy,
            "chunks": [],
            "citations": [],
            "guardrail_issues": guard_in["issues"],
            "sanitized_query": guard_in["sanitized_query"],
        }

    sanitized_chunks, chunk_issues = sanitize_retrieved_chunks(chunks)
    citations = _build_citations(sanitized_chunks)

    return {
        "early_answer": None,
        "strategy": strategy,
        "chunks": sanitized_chunks,
        "citations": citations,
        "guardrail_issues": guard_in["issues"] + chunk_issues,
        "sanitized_query": guard_in["sanitized_query"],
    }


# ── Endpoints ────────────────────────────────────────────────

@router.post("/query", response_model=InternalQueryResponse)
async def handle_internal_query(request: InternalQueryRequest):
    """Run the full ReBAC-filtered RAG pipeline synchronously."""
    start_time = time.time()
    trace_id = str(uuid.uuid4())
    prep = await _prepare_retrieval(request, trace_id, start_time)

    if prep["early_answer"] is not None:
        return InternalQueryResponse(
            answer=prep["early_answer"],
            citations=[],
            trace_id=trace_id,
            latency_ms=round((time.time() - start_time) * 1000, 2),
            retrieval_strategy=prep["strategy"],
            guardrail_issues=prep["guardrail_issues"],
        )

    history_payload = [{"role": t.role, "content": t.content} for t in request.conversation_history]
    llm_out = await generate_response(
        system_prompt=SYSTEM_PROMPT,
        user_query=prep["sanitized_query"],
        context_chunks=prep["chunks"],
        conversation_history=history_payload,
    )
    guard_out = await check_output_guardrails(llm_out["response"], prep["chunks"])
    eval_scores = compute_rag_eval_metrics(
        request.query, guard_out["sanitized_response"], prep["chunks"]
    )

    return InternalQueryResponse(
        answer=guard_out["sanitized_response"],
        citations=prep["citations"],
        trace_id=trace_id,
        latency_ms=round((time.time() - start_time) * 1000, 2),
        retrieval_strategy=prep["strategy"],
        eval_scores=eval_scores,
        guardrail_issues=prep["guardrail_issues"] + guard_out["issues"],
    )


@router.post("/query/stream")
async def handle_internal_query_stream(request: InternalQueryRequest):
    """Stream retrieval metadata, answer tokens, and final evaluation metrics over SSE."""
    start_time = time.time()
    trace_id = str(uuid.uuid4())
    prep = await _prepare_retrieval(request, trace_id, start_time)

    async def event_generator():
        citations_json = [c.model_dump() for c in prep["citations"]]
        yield _format_sse("meta", {
            "trace_id": trace_id,
            "retrieval_strategy": prep["strategy"],
            "citations": citations_json,
            "guardrail_issues": prep["guardrail_issues"],
        })

        if prep["early_answer"] is not None:
            early = prep["early_answer"]
            yield _format_sse("token", {"text": early})
            yield _format_sse("done", {
                "trace_id": trace_id,
                "answer": early,
                "citations": [],
                "latency_ms": round((time.time() - start_time) * 1000, 2),
                "retrieval_strategy": prep["strategy"],
                "eval_scores": None,
                "guardrail_issues": prep["guardrail_issues"],
            })
            return

        history_payload = [{"role": t.role, "content": t.content} for t in request.conversation_history]
        chunks_buf: list[str] = []
        async for token in generate_response_stream(
            system_prompt=SYSTEM_PROMPT,
            user_query=prep["sanitized_query"],
            context_chunks=prep["chunks"],
            conversation_history=history_payload,
        ):
            chunks_buf.append(token)
            yield _format_sse("token", {"text": token})

        raw_answer = "".join(chunks_buf)
        guard_out = await check_output_guardrails(raw_answer, prep["chunks"])
        eval_scores = compute_rag_eval_metrics(
            request.query, guard_out["sanitized_response"], prep["chunks"]
        )

        yield _format_sse("done", {
            "trace_id": trace_id,
            "answer": guard_out["sanitized_response"],
            "citations": citations_json,
            "latency_ms": round((time.time() - start_time) * 1000, 2),
            "retrieval_strategy": prep["strategy"],
            "eval_scores": eval_scores,
            "guardrail_issues": prep["guardrail_issues"] + guard_out["issues"],
        })

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
        },
    )

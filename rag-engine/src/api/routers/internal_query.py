"""
Internal query endpoint — called by the Spring Boot rebac-gateway.

Runs the LangGraph query planner & retrieval state graph, guardrails,
LLM synthesis (sync or SSE stream), groundedness evaluation, and Prometheus metrics.
"""

import json
import logging
import time
import uuid
from typing import Any, Optional

from fastapi import APIRouter
from fastapi.responses import StreamingResponse
from prometheus_client import Counter, Histogram
from pydantic import BaseModel, Field

from src.generation.llm_gateway import generate_response, generate_response_stream
from src.guardrails.guardrails import check_output_guardrails, compute_rag_eval_metrics
from src.retrieval.query_planner import run_query_planner

logger = logging.getLogger(__name__)
router = APIRouter()

RAG_QUERIES_TOTAL = Counter(
    "rag_queries_total",
    "Total RAG queries processed by status and strategy",
    ["strategy", "status"],
)
RAG_QUERY_LATENCY = Histogram(
    "rag_query_latency_seconds",
    "End-to-end RAG query latency in seconds",
    ["strategy"],
    buckets=(0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0),
)
RAG_GUARDRAIL_TRIGGERS = Counter(
    "rag_guardrail_triggers_total",
    "Number of guardrail issues triggered across queries",
)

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
    rewritten_query: Optional[str] = None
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
) -> dict[str, Any]:
    strategy = request.options.retrieval_strategy if request.options else "auto"
    max_sources = request.options.max_sources if request.options else 5
    history_payload = [{"role": t.role, "content": t.content} for t in request.conversation_history]

    logger.info(
        "Processing query via LangGraph planner: user=%s, docs=%d, strategy=%s, trace=%s",
        request.user_id,
        len(request.authorized_doc_ids),
        strategy,
        trace_id,
    )

    state = await run_query_planner(
        query=request.query,
        authorized_doc_ids=request.authorized_doc_ids,
        strategy=strategy,
        max_sources=max_sources,
        conversation_history=history_payload,
    )

    issues = state.get("guardrail_issues", [])
    if issues:
        RAG_GUARDRAIL_TRIGGERS.inc(len(issues))

    citations = _build_citations(state.get("chunks", []))
    return {
        "early_answer": state.get("early_answer"),
        "strategy": strategy,
        "rewritten_query": state.get("rewritten_query") or request.query,
        "chunks": state.get("chunks", []),
        "citations": citations,
        "guardrail_issues": issues,
        "sanitized_query": state.get("sanitized_query") or request.query,
        "history_payload": history_payload,
    }


def _record_metrics(strategy: str, status: str, start_time: float) -> float:
    elapsed = time.time() - start_time
    RAG_QUERIES_TOTAL.labels(strategy=strategy, status=status).inc()
    RAG_QUERY_LATENCY.labels(strategy=strategy).observe(elapsed)
    return round(elapsed * 1000, 2)


# ── Endpoints ────────────────────────────────────────────────

@router.post("/query", response_model=InternalQueryResponse)
async def handle_internal_query(request: InternalQueryRequest):
    """Run the full ReBAC-filtered LangGraph RAG pipeline synchronously."""
    start_time = time.time()
    trace_id = str(uuid.uuid4())
    prep = await _prepare_retrieval(request, trace_id)

    if prep["early_answer"] is not None:
        status = "empty" if not prep["guardrail_issues"] else "blocked"
        latency_ms = _record_metrics(prep["strategy"], status, start_time)
        return InternalQueryResponse(
            answer=prep["early_answer"],
            citations=[],
            trace_id=trace_id,
            latency_ms=latency_ms,
            retrieval_strategy=prep["strategy"],
            rewritten_query=prep["rewritten_query"],
            guardrail_issues=prep["guardrail_issues"],
        )

    llm_out = await generate_response(
        system_prompt=SYSTEM_PROMPT,
        user_query=prep["sanitized_query"],
        context_chunks=prep["chunks"],
        conversation_history=prep["history_payload"],
    )
    guard_out = await check_output_guardrails(llm_out["response"], prep["chunks"])
    if guard_out["issues"]:
        RAG_GUARDRAIL_TRIGGERS.inc(len(guard_out["issues"]))

    eval_scores = compute_rag_eval_metrics(
        request.query, guard_out["sanitized_response"], prep["chunks"]
    )
    latency_ms = _record_metrics(prep["strategy"], "ok", start_time)

    return InternalQueryResponse(
        answer=guard_out["sanitized_response"],
        citations=prep["citations"],
        trace_id=trace_id,
        latency_ms=latency_ms,
        retrieval_strategy=prep["strategy"],
        rewritten_query=prep["rewritten_query"],
        eval_scores=eval_scores,
        guardrail_issues=prep["guardrail_issues"] + guard_out["issues"],
    )


@router.post("/query/stream")
async def handle_internal_query_stream(request: InternalQueryRequest):
    """Stream retrieval metadata, answer tokens, and final evaluation metrics over SSE."""
    start_time = time.time()
    trace_id = str(uuid.uuid4())
    prep = await _prepare_retrieval(request, trace_id)

    async def event_generator():
        citations_json = [c.model_dump() for c in prep["citations"]]
        yield _format_sse("meta", {
            "trace_id": trace_id,
            "retrieval_strategy": prep["strategy"],
            "rewritten_query": prep["rewritten_query"],
            "citations": citations_json,
            "guardrail_issues": prep["guardrail_issues"],
        })

        if prep["early_answer"] is not None:
            early = prep["early_answer"]
            status = "empty" if not prep["guardrail_issues"] else "blocked"
            latency_ms = _record_metrics(prep["strategy"], status, start_time)
            yield _format_sse("token", {"text": early})
            yield _format_sse("done", {
                "trace_id": trace_id,
                "answer": early,
                "citations": [],
                "latency_ms": latency_ms,
                "retrieval_strategy": prep["strategy"],
                "rewritten_query": prep["rewritten_query"],
                "eval_scores": None,
                "guardrail_issues": prep["guardrail_issues"],
            })
            return

        chunks_buf: list[str] = []
        async for token in generate_response_stream(
            system_prompt=SYSTEM_PROMPT,
            user_query=prep["sanitized_query"],
            context_chunks=prep["chunks"],
            conversation_history=prep["history_payload"],
        ):
            chunks_buf.append(token)
            yield _format_sse("token", {"text": token})

        raw_answer = "".join(chunks_buf)
        guard_out = await check_output_guardrails(raw_answer, prep["chunks"])
        if guard_out["issues"]:
            RAG_GUARDRAIL_TRIGGERS.inc(len(guard_out["issues"]))

        eval_scores = compute_rag_eval_metrics(
            request.query, guard_out["sanitized_response"], prep["chunks"]
        )
        latency_ms = _record_metrics(prep["strategy"], "ok", start_time)

        yield _format_sse("done", {
            "trace_id": trace_id,
            "answer": guard_out["sanitized_response"],
            "citations": citations_json,
            "latency_ms": latency_ms,
            "retrieval_strategy": prep["strategy"],
            "rewritten_query": prep["rewritten_query"],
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

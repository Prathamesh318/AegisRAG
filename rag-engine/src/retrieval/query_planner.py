"""
LangGraph Query Planner & Retrieval Orchestrator.

Builds an explicit state-machine graph:
  guardrails -> (early exit | plan_and_rewrite -> parallel_retrieve_and_sanitize)
"""

import asyncio
import logging
import re
from typing import Any, Optional, TypedDict

from langgraph.graph import END, StateGraph

from src.generation.llm_gateway import generate_embeddings_batch
from src.guardrails.guardrails import check_input_guardrails, sanitize_retrieved_chunks
from src.retrieval.hybrid_retriever import hybrid_search, limit_by_sources
from src.retrieval.reranker import rerank_chunks

logger = logging.getLogger(__name__)

_FOLLOWUP_RE = re.compile(
    r"\b(it|its|that|those|these|them|this|expand|elaborate|more details|second point|first point|why|how so)\b",
    re.IGNORECASE,
)


class PlannerState(TypedDict):
    query: str
    authorized_doc_ids: set[str]
    strategy: str
    max_sources: int
    conversation_history: list[dict[str, str]]
    early_answer: Optional[str]
    sanitized_query: str
    rewritten_query: str
    sub_queries: list[str]
    resolved_strategy: str
    chunks: list[dict[str, Any]]
    guardrail_issues: list[str]


def _rewrite_conversational_query(
    query: str, history: list[dict[str, str]]
) -> str:
    """Resolve conversational pronouns using the most recent prior user turn."""
    if not history or len(query.split()) > 16:
        return query
    if not _FOLLOWUP_RE.search(query):
        return query

    prior_user_turns = [
        (t.get("content") or "").strip()
        for t in history
        if t.get("role") == "user" and (t.get("content") or "").strip()
    ]
    if not prior_user_turns:
        return query

    topic = prior_user_turns[-1][:140].rstrip("? .")
    return f"{query} (context: {topic})"


def _decompose_sub_queries(query: str) -> list[str]:
    """Split comparative or two-part questions into up to 2 focused sub-queries."""
    comp = re.match(r"^\s*compare\s+(.+?)\s+(?:and|vs\.?|versus)\s+(.+?)[?.!]*$", query, re.I)
    if comp:
        left, right = comp.group(1).strip(), comp.group(2).strip()
        if len(left) >= 3 and len(right) >= 3:
            return [left, right]

    parts = [p.strip() for p in re.split(r"\s*;\s*|\band also\b", query, flags=re.I) if p.strip()]
    if len(parts) == 2 and all(len(p.split()) >= 2 for p in parts):
        return parts

    return [query]


def _route_strategy(query: str, requested_strategy: str) -> str:
    """Route 'auto' strategy cleanly while honoring explicit caller overrides."""
    if requested_strategy != "auto":
        return requested_strategy
    # Multi-store hybrid remains optimal for enterprise recall; exact IDs/quotes benefit too.
    return "hybrid"


async def _node_guardrails(state: PlannerState) -> dict[str, Any]:
    guard_in = await check_input_guardrails(state["query"])
    if not guard_in["safe"]:
        return {
            "early_answer": f"Query blocked by input guardrails: {'; '.join(guard_in['issues'])}",
            "sanitized_query": guard_in["sanitized_query"],
            "rewritten_query": state["query"],
            "guardrail_issues": guard_in["issues"],
            "chunks": [],
        }

    if not state["authorized_doc_ids"]:
        return {
            "early_answer": "You do not have access to any documents.",
            "sanitized_query": guard_in["sanitized_query"],
            "rewritten_query": state["query"],
            "guardrail_issues": guard_in["issues"],
            "chunks": [],
        }

    return {
        "early_answer": None,
        "sanitized_query": guard_in["sanitized_query"],
        "guardrail_issues": guard_in["issues"],
    }


async def _node_plan(state: PlannerState) -> dict[str, Any]:
    base_query = state["sanitized_query"]
    rewritten = _rewrite_conversational_query(base_query, state["conversation_history"])
    sub_queries = _decompose_sub_queries(rewritten)
    resolved_strategy = _route_strategy(rewritten, state["strategy"])
    return {
        "rewritten_query": rewritten,
        "sub_queries": sub_queries,
        "resolved_strategy": resolved_strategy,
    }


async def _node_retrieve(state: PlannerState) -> dict[str, Any]:
    sub_queries = state["sub_queries"] or [state["rewritten_query"]]
    embeddings = await generate_embeddings_batch(sub_queries)

    search_tasks = [
        hybrid_search(
            query=sq,
            query_embedding=emb,
            authorized_doc_ids=state["authorized_doc_ids"],
            strategy=state["resolved_strategy"],
            max_sources=state["max_sources"],
        )
        for sq, emb in zip(sub_queries, embeddings)
    ]
    per_query_results = await asyncio.gather(*search_tasks, return_exceptions=True)

    merged_by_id: dict[str, dict[str, Any]] = {}
    for outcome in per_query_results:
        if isinstance(outcome, Exception):
            logger.warning("Sub-query retrieval error: %s", outcome)
            continue
        for chunk in outcome:
            cid = chunk.get("chunk_id")
            if cid and cid not in merged_by_id:
                merged_by_id[cid] = chunk

    chunks = list(merged_by_id.values())
    if len(sub_queries) > 1 and chunks:
        chunks = await rerank_chunks(
            state["rewritten_query"], chunks, top_n=max(state["max_sources"] * 3, 12)
        )
        chunks = limit_by_sources(chunks, state["max_sources"])

    if not chunks:
        return {
            "early_answer": (
                f"No matching passages were found across your {len(state['authorized_doc_ids'])} "
                "authorized document(s) for this query."
            ),
            "chunks": [],
        }

    sanitized_chunks, chunk_issues = sanitize_retrieved_chunks(chunks)
    return {
        "chunks": sanitized_chunks,
        "guardrail_issues": state["guardrail_issues"] + chunk_issues,
    }


def _route_after_guardrails(state: PlannerState) -> str:
    return END if state.get("early_answer") is not None else "plan"


def _build_planner_graph():
    workflow = StateGraph(PlannerState)
    workflow.add_node("guardrails", _node_guardrails)
    workflow.add_node("plan", _node_plan)
    workflow.add_node("retrieve", _node_retrieve)
    workflow.set_entry_point("guardrails")
    workflow.add_conditional_edges("guardrails", _route_after_guardrails)
    workflow.add_edge("plan", "retrieve")
    workflow.add_edge("retrieve", END)
    return workflow.compile()


_PLANNER_GRAPH = _build_planner_graph()


async def run_query_planner(
    query: str,
    authorized_doc_ids: set[str],
    strategy: str = "auto",
    max_sources: int = 5,
    conversation_history: Optional[list[dict[str, str]]] = None,
) -> PlannerState:
    """Execute the LangGraph query planning and retrieval state graph."""
    initial: PlannerState = {
        "query": query,
        "authorized_doc_ids": authorized_doc_ids,
        "strategy": strategy,
        "max_sources": max_sources,
        "conversation_history": conversation_history or [],
        "early_answer": None,
        "sanitized_query": query,
        "rewritten_query": query,
        "sub_queries": [query],
        "resolved_strategy": strategy,
        "chunks": [],
        "guardrail_issues": [],
    }
    return await _PLANNER_GRAPH.ainvoke(initial)

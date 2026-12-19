"""
LLM Gateway — Abstraction layer for LLM API calls.

Provides a unified interface for generating responses from different
LLM providers (OpenAI, OpenRouter, Azure OpenAI, etc.) with graceful
fallback when API quotas/limits are reached.
"""

import asyncio
import hashlib
import logging
import math
import re
from typing import Any, AsyncIterator, Optional

import openai

from src.api.config import get_settings

logger = logging.getLogger(__name__)

_openai_client: Optional[openai.AsyncOpenAI] = None


def get_openai_client() -> openai.AsyncOpenAI:
    """Get or create the OpenAI-compatible async client (supports OpenAI and OpenRouter)."""
    global _openai_client
    if _openai_client is None:
        settings = get_settings()
        base_url = settings.openai_base_url.strip()
        if not base_url and settings.openai_api_key.startswith("sk-or-"):
            base_url = "https://openrouter.ai/api/v1"
        kwargs: dict[str, Any] = {
            "api_key": settings.openai_api_key,
            "timeout": 15.0,
            "max_retries": 1,
        }
        if base_url:
            kwargs["base_url"] = base_url
        _openai_client = openai.AsyncOpenAI(**kwargs)
    return _openai_client


def _local_hash_embedding(text: str, dim: int) -> list[float]:
    """Deterministic L2-normalized feature-hash embedding fallback."""
    vec = [0.0] * dim
    tokens = re.findall(r"[a-z0-9_]+", (text or "").lower())
    if not tokens:
        vec[0] = 1.0
        return vec

    features = list(tokens) + [f"{tokens[i]}_{tokens[i+1]}" for i in range(len(tokens) - 1)]
    for feat in features:
        digest = hashlib.sha256(feat.encode("utf-8")).digest()
        idx = int.from_bytes(digest[:4], "big") % dim
        sign = 1.0 if (digest[4] & 1) == 0 else -1.0
        vec[idx] += sign

    norm = math.sqrt(sum(v * v for v in vec)) or 1.0
    return [v / norm for v in vec]


def _extractive_fallback(user_query: str, context_chunks: list[dict[str, Any]], reason: str) -> dict[str, Any]:
    """Build a grounded answer directly from retrieved authorized chunks when LLM API is unavailable."""
    snippets = []
    for i, chunk in enumerate(context_chunks[:3], 1):
        title = chunk.get("title") or chunk.get("document_id", "unknown")
        content = (chunk.get("content") or "").strip().replace("\n", " ")
        snippets.append(f"[{i}] ({title}): {content[:320]}")

    answer = (
        f"Grounded summary from your authorized documents for '{user_query}':\n\n"
        + "\n\n".join(snippets)
        + f"\n\n(Note: LLM synthesis fell back to extractive mode: {reason})"
    )
    return {
        "response": answer,
        "model": "extractive-fallback",
        "usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
        "finish_reason": "fallback",
    }


def _build_chat_messages(
    system_prompt: str,
    user_query: str,
    context_chunks: list[dict[str, Any]],
    conversation_history: Optional[list[dict[str, str]]] = None,
) -> list[dict[str, str]]:
    """Build chat completion messages with system prompt, recent history, and grounded context."""
    context_text = build_context(context_chunks)
    messages: list[dict[str, str]] = [{"role": "system", "content": system_prompt}]
    if conversation_history:
        for turn in conversation_history[-10:]:
            role = turn.get("role")
            content = (turn.get("content") or "").strip()
            if role in ("user", "assistant") and content:
                messages.append({"role": role, "content": content})
    messages.append(
        {"role": "user", "content": f"Context:\n{context_text}\n\nQuestion: {user_query}"}
    )
    return messages


async def generate_response(
    system_prompt: str,
    user_query: str,
    context_chunks: list[dict[str, Any]],
    max_tokens: int = 2048,
    temperature: float = 0.1,
    conversation_history: Optional[list[dict[str, str]]] = None,
) -> dict[str, Any]:
    """
    Generate an LLM response with provided context chunks and optional prior conversation turns.
    """
    settings = get_settings()
    client = get_openai_client()
    messages = _build_chat_messages(system_prompt, user_query, context_chunks, conversation_history)

    if not settings.openai_api_key or settings.openai_api_key.startswith("sk-your-"):
        return _extractive_fallback(user_query, context_chunks, "OPENAI_API_KEY not configured")

    try:
        completion = await client.chat.completions.create(
            model=settings.openai_model,
            messages=messages,
            max_tokens=max_tokens,
            temperature=temperature,
        )

        choice = completion.choices[0]
        content = (choice.message.content or "").strip()
        if not content:
            reasoning = getattr(choice.message, "reasoning", None)
            if isinstance(reasoning, str) and reasoning.strip():
                content = reasoning.strip()

        if not content:
            return _extractive_fallback(user_query, context_chunks, "empty LLM completion")

        usage = completion.usage
        result = {
            "response": content,
            "model": completion.model or settings.openai_model,
            "usage": {
                "prompt_tokens": usage.prompt_tokens if usage else 0,
                "completion_tokens": usage.completion_tokens if usage else 0,
                "total_tokens": usage.total_tokens if usage else 0,
            },
            "finish_reason": choice.finish_reason or "stop",
        }

        logger.info(
            f"LLM response generated: model={result['model']}, "
            f"tokens={result['usage']['total_tokens']}"
        )
        return result

    except Exception as e:
        logger.warning(f"LLM generation failed, using extractive fallback: {e}")
        return _extractive_fallback(user_query, context_chunks, str(e)[:180])


async def generate_response_stream(
    system_prompt: str,
    user_query: str,
    context_chunks: list[dict[str, Any]],
    max_tokens: int = 2048,
    temperature: float = 0.1,
    conversation_history: Optional[list[dict[str, str]]] = None,
) -> AsyncIterator[str]:
    """
    Stream LLM response tokens incrementally, falling back to word-chunked
    extractive mode if the provider is unavailable or errors before producing tokens.
    """
    settings = get_settings()
    messages = _build_chat_messages(system_prompt, user_query, context_chunks, conversation_history)

    if not settings.openai_api_key or settings.openai_api_key.startswith("sk-your-"):
        fallback = _extractive_fallback(user_query, context_chunks, "OPENAI_API_KEY not configured")["response"]
        for part in re.findall(r"\S+\s*", fallback):
            yield part
            await asyncio.sleep(0.01)
        return

    emitted = False
    try:
        client = get_openai_client()
        stream = await client.chat.completions.create(
            model=settings.openai_model,
            messages=messages,
            max_tokens=max_tokens,
            temperature=temperature,
            stream=True,
        )
        async for chunk in stream:
            if not chunk.choices:
                continue
            delta = chunk.choices[0].delta
            token = getattr(delta, "content", None) or getattr(delta, "reasoning", None)
            if token:
                emitted = True
                yield token
        if not emitted:
            fallback = _extractive_fallback(user_query, context_chunks, "empty LLM stream")["response"]
            yield fallback
    except Exception as e:
        logger.warning(f"LLM streaming failed, falling back: {e}")
        if not emitted:
            fallback = _extractive_fallback(user_query, context_chunks, str(e)[:180])["response"]
            for part in re.findall(r"\S+\s*", fallback):
                yield part
                await asyncio.sleep(0.01)


async def generate_embedding(text: str) -> list[float]:
    """Generate an embedding vector for a text string, falling back locally if API is unavailable."""
    vectors = await generate_embeddings_batch([text])
    return vectors[0]


async def generate_embeddings_batch(texts: list[str]) -> list[list[float]]:
    """Generate embeddings for a batch of texts, falling back to local feature hashing if needed."""
    settings = get_settings()
    if not texts:
        return []

    if settings.openai_api_key and not settings.openai_api_key.startswith("sk-your-"):
        try:
            client = get_openai_client()
            response = await client.embeddings.create(
                model=settings.openai_embedding_model,
                input=texts,
                dimensions=settings.embedding_dimensions,
            )
            return [item.embedding for item in response.data]
        except Exception as e:
            logger.warning(f"Remote embedding failed, using local hash embedding fallback: {e}")

    return [_local_hash_embedding(t, settings.embedding_dimensions) for t in texts]


def build_context(chunks: list[dict[str, Any]], max_tokens: int = 6000) -> str:
    """Build a context string from retrieved chunks, staying within token limits."""
    context_parts = []
    total_tokens = 0

    for i, chunk in enumerate(chunks, 1):
        content = chunk.get("content", "")
        token_count = chunk.get("token_count", len(content) // 4)

        if total_tokens + token_count > max_tokens:
            break

        source = chunk.get("document_id", "unknown")
        context_parts.append(f"[Source {i}: {source}]\n{content}\n")
        total_tokens += token_count

    return "\n".join(context_parts)

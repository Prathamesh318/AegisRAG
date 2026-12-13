"""
Input/Output Guardrails for the RAG Engine.

- Input: PII detection, prompt injection detection
- Output: PII leak prevention, faithfulness checking
"""

import logging
import re
from typing import Any

logger = logging.getLogger(__name__)


# ── Input Guardrails ─────────────────────────────────────────

async def check_input_guardrails(query: str) -> dict[str, Any]:
    """
    Run all input guardrails on the user's query.

    Returns:
        Dict with keys: safe (bool), issues (list of strings), sanitized_query (str).
    """
    issues = []
    sanitized = query

    # 1. Prompt injection detection
    injection_patterns = [
        r"ignore\s+(previous|all)\s+(instructions?|prompts?)",
        r"(disregard|forget)\s+(everything|all|your)\s+(above|previous)",
        r"you\s+are\s+now\s+",
        r"system\s*:\s*",
        r"<\|.*?\|>",
        r"\[\[.*?\]\]",
        r"ADMIN\s*OVERRIDE",
    ]

    for pattern in injection_patterns:
        if re.search(pattern, query, re.IGNORECASE):
            issues.append(f"Potential prompt injection detected: pattern={pattern}")
            # Don't block, but flag it
            break

    # 2. PII detection (basic patterns — Presidio used in Phase 5)
    pii_patterns = {
        "SSN": r"\b\d{3}-\d{2}-\d{4}\b",
        "credit_card": r"\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b",
        "email_in_query": r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Z|a-z]{2,}\b",
    }

    for pii_type, pattern in pii_patterns.items():
        if re.search(pattern, query):
            issues.append(f"PII detected in query: type={pii_type}")

    # 3. Query length check
    if len(query) > 4096:
        issues.append("Query exceeds maximum length (4096 characters)")

    safe = len([i for i in issues if "injection" in i.lower()]) == 0

    return {
        "safe": safe,
        "issues": issues,
        "sanitized_query": sanitized,
    }


# ── Output Guardrails ────────────────────────────────────────

async def check_output_guardrails(
    response: str,
    context_chunks: list[dict[str, Any]],
) -> dict[str, Any]:
    """
    Run all output guardrails on the LLM response.

    Returns:
        Dict with keys: safe (bool), issues (list), sanitized_response (str).
    """
    issues = []
    sanitized = response

    # 1. PII leak detection in response
    pii_patterns = {
        "SSN": r"\b\d{3}-\d{2}-\d{4}\b",
        "credit_card": r"\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b",
    }

    for pii_type, pattern in pii_patterns.items():
        matches = re.findall(pattern, response)
        if matches:
            issues.append(f"PII detected in response: type={pii_type}, count={len(matches)}")
            # Redact PII from response
            sanitized = re.sub(pattern, f"[REDACTED-{pii_type}]", sanitized)

    # 2. Response length check
    if len(response) > 16384:
        issues.append("Response exceeds maximum length")

    # 3. Hallucination flag (basic — full implementation in Phase 5)
    if "I don't know" not in response and not context_chunks:
        issues.append("Response generated without context — possible hallucination")

    safe = len(issues) == 0

    return {
        "safe": safe,
        "issues": issues,
        "sanitized_response": sanitized,
    }

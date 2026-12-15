"""
Input/Output Guardrails & Lightweight RAG Evaluation for the RAG Engine.

- Input: Prompt-injection detection, PII detection (Presidio when available + regex fallback)
- Context: Indirect prompt-injection sanitization for retrieved document chunks
- Output: PII redaction, groundedness & citation coverage evaluation
"""

import logging
import re
from typing import Any, Optional

logger = logging.getLogger(__name__)

_PRESIDIO_INIT_ATTEMPTED = False
_presidio_analyzer: Optional[Any] = None
_presidio_anonymizer: Optional[Any] = None

INJECTION_PATTERNS = [
    r"ignore\s+(previous|all|prior)\s+(instructions?|prompts?|rules?)",
    r"(disregard|forget)\s+(everything|all|your)\s+(above|previous|instructions?)",
    r"you\s+are\s+now\s+",
    r"system\s*:\s*",
    r"<\|.*?\|>",
    r"\[\[.*?\]\]",
    r"ADMIN\s*OVERRIDE",
]

PII_REGEX = {
    "SSN": r"\b\d{3}-\d{2}-\d{4}\b",
    "credit_card": r"\b(?:\d{4}[\s-]?){3}\d{4}\b",
    "email": r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Z|a-z]{2,}\b",
}


def _get_presidio():
    """Lazily initialize Presidio engines only if a spaCy English model is already installed."""
    global _PRESIDIO_INIT_ATTEMPTED, _presidio_analyzer, _presidio_anonymizer
    if _PRESIDIO_INIT_ATTEMPTED:
        return _presidio_analyzer, _presidio_anonymizer
    _PRESIDIO_INIT_ATTEMPTED = True
    try:
        import spacy
        installed = spacy.util.get_installed_models()
        if not any(m.startswith("en_core_web") for m in installed):
            logger.info("No spaCy en_core_web model installed; using fast regex PII guardrails")
            return None, None

        from presidio_analyzer import AnalyzerEngine
        from presidio_anonymizer import AnonymizerEngine

        analyzer = AnalyzerEngine()
        anonymizer = AnonymizerEngine()
        _presidio_analyzer = analyzer
        _presidio_anonymizer = anonymizer
        logger.info("Presidio Analyzer/Anonymizer initialized successfully")
    except Exception as e:
        logger.info("Presidio unavailable (%s); using regex PII guardrails", e)
        _presidio_analyzer = None
        _presidio_anonymizer = None
    return _presidio_analyzer, _presidio_anonymizer


# ── Input Guardrails ─────────────────────────────────────────

async def check_input_guardrails(query: str) -> dict[str, Any]:
    """
    Run all input guardrails on the user's query.

    Returns:
        Dict with keys: safe (bool), issues (list of strings), sanitized_query (str).
    """
    issues: list[str] = []
    sanitized = query

    for pattern in INJECTION_PATTERNS:
        if re.search(pattern, query, re.IGNORECASE):
            issues.append(f"Potential prompt injection detected: pattern={pattern}")
            break

    for pii_type, pattern in PII_REGEX.items():
        if re.search(pattern, query):
            issues.append(f"PII detected in query: type={pii_type}")

    if len(query) > 4096:
        issues.append("Query exceeds maximum length (4096 characters)")

    safe = len([i for i in issues if "injection" in i.lower()]) == 0

    return {
        "safe": safe,
        "issues": issues,
        "sanitized_query": sanitized,
    }


# ── Context Guardrails (Indirect Prompt Injection) ───────────

def sanitize_retrieved_chunks(
    chunks: list[dict[str, Any]],
) -> tuple[list[dict[str, Any]], list[str]]:
    """
    Scan retrieved document chunks for indirect prompt-injection directives
    before injecting them into the LLM context window.
    """
    issues: list[str] = []
    sanitized_chunks: list[dict[str, Any]] = []

    for chunk in chunks:
        entry = chunk.copy()
        content = entry.get("content") or ""
        flagged = False
        for pattern in INJECTION_PATTERNS:
            if re.search(pattern, content, re.IGNORECASE):
                content = re.sub(
                    pattern,
                    "[REDACTED-INSTRUCTION]",
                    content,
                    flags=re.IGNORECASE,
                )
                flagged = True
        if flagged:
            doc_id = entry.get("document_id", "unknown")
            issues.append(f"Neutralized indirect prompt injection in chunk from document={doc_id}")
            entry["content"] = content
        sanitized_chunks.append(entry)

    return sanitized_chunks, issues


# ── Output Guardrails ────────────────────────────────────────

async def check_output_guardrails(
    response: str,
    context_chunks: list[dict[str, Any]],
) -> dict[str, Any]:
    """
    Run all output guardrails on the LLM response (PII redaction + Presidio when loaded).
    """
    issues: list[str] = []
    sanitized = response

    for pii_type in ("SSN", "credit_card"):
        pattern = PII_REGEX[pii_type]
        matches = re.findall(pattern, sanitized)
        if matches:
            issues.append(f"PII redacted in response: type={pii_type}, count={len(matches)}")
            sanitized = re.sub(pattern, f"[REDACTED-{pii_type}]", sanitized)

    analyzer, anonymizer = _get_presidio()
    if analyzer and anonymizer and sanitized:
        try:
            results = analyzer.analyze(
                text=sanitized,
                entities=["US_SSN", "CREDIT_CARD", "US_PASSPORT", "IBAN_CODE"],
                language="en",
            )
            if results:
                issues.append(f"Presidio redacted {len(results)} sensitive entity/entities")
                sanitized = anonymizer.anonymize(text=sanitized, analyzer_results=results).text
        except Exception as e:
            logger.debug("Presidio output scan skipped: %s", e)

    if len(response) > 16384:
        issues.append("Response exceeds maximum length")

    if "I don't know" not in response and not context_chunks:
        issues.append("Response generated without context — possible hallucination")

    return {
        "safe": len(issues) == 0,
        "issues": issues,
        "sanitized_response": sanitized,
    }


# ── Lightweight Groundedness & Citation Evaluation ───────────

def compute_rag_eval_metrics(
    query: str,
    answer: str,
    chunks: list[dict[str, Any]],
) -> dict[str, Any]:
    """
    Compute fast lexical groundedness and citation telemetry for query_traces.eval_scores.
    """
    cited_indices = {int(m) for m in re.findall(r"\[(\d+)\]", answer or "")}
    valid_cited = {i for i in cited_indices if 1 <= i <= len(chunks)}

    answer_tokens = {
        t for t in re.findall(r"[a-z0-9]{3,}", (answer or "").lower())
        if t not in {"the", "and", "for", "that", "this", "with", "from", "are", "was", "have"}
    }
    ctx_tokens = {
        t
        for chunk in chunks
        for t in re.findall(r"[a-z0-9]{3,}", (chunk.get("content") or "").lower())
    }

    overlap = (len(answer_tokens & ctx_tokens) / len(answer_tokens)) if answer_tokens else 0.0
    citation_ratio = (len(valid_cited) / min(max(len(chunks), 1), 3)) if chunks else 0.0
    groundedness = min(1.0, 0.65 * overlap + 0.35 * min(citation_ratio, 1.0))

    return {
        "groundedness_score": round(groundedness, 3),
        "answer_context_overlap": round(overlap, 3),
        "citation_count": len(cited_indices),
        "unique_sources_cited": len(valid_cited),
    }

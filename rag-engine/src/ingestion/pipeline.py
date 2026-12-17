"""
Document Ingestion Pipeline

Extracts text from inline content or supported files (.txt, .md, .pdf, .docx,
.json, .yaml, .csv), splits into overlapping chunks, generates embeddings, and
indexes into Milvus, Elasticsearch, and Neo4j.
"""

import base64
import hashlib
import logging
import os
import re
import tempfile
from typing import Any, Optional

from src.db import elasticsearch_client, milvus_client, minio_client, neo4j_client
from src.generation.llm_gateway import generate_embeddings_batch

logger = logging.getLogger(__name__)

DEFAULT_CHUNK_CHARS = 1200
DEFAULT_OVERLAP_CHARS = 200


def _extract_from_path(file_path: str, mime_type: Optional[str] = None) -> str:
    ext = os.path.splitext(file_path)[1].lower()
    if ext == ".pdf" or (mime_type and "pdf" in mime_type.lower()):
        import fitz  # PyMuPDF

        with fitz.open(file_path) as doc:
            return "\n\n".join(page.get_text("text") for page in doc).strip()

    if ext == ".docx" or (mime_type and "wordprocessingml" in mime_type.lower()):
        from docx import Document as DocxDocument

        doc = DocxDocument(file_path)
        return "\n".join(p.text for p in doc.paragraphs if p.text.strip()).strip()

    with open(file_path, "r", encoding="utf-8", errors="replace") as f:
        return f.read().strip()


async def extract_text(
    file_path: str,
    mime_type: Optional[str] = None,
    content: Optional[str] = None,
    content_base64: Optional[str] = None,
    minio_bucket: Optional[str] = None,
    minio_object_key: Optional[str] = None,
) -> str:
    """Extract plain text from inline content, MinIO object, base64 bytes, or a file on disk."""
    if content and content.strip():
        return content.strip()

    raw_bytes: Optional[bytes] = None
    if minio_object_key:
        raw_bytes = await minio_client.download_object(minio_bucket, minio_object_key)
    elif content_base64:
        raw_bytes = base64.b64decode(content_base64)

    if raw_bytes is not None:
        suffix = os.path.splitext(minio_object_key or file_path or "")[1] or ".txt"
        with tempfile.NamedTemporaryFile(suffix=suffix, delete=True) as tmp:
            tmp.write(raw_bytes)
            tmp.flush()
            return _extract_from_path(tmp.name, mime_type=mime_type)

    if not file_path or not os.path.exists(file_path):
        raise FileNotFoundError(f"Document file not found and no inline/MinIO content provided: {file_path}")

    return _extract_from_path(file_path, mime_type=mime_type)


def chunk_text(
    text: str,
    chunk_chars: int = DEFAULT_CHUNK_CHARS,
    overlap_chars: int = DEFAULT_OVERLAP_CHARS,
) -> list[str]:
    """Split text into overlapping chunks along paragraph/word boundaries."""
    cleaned = re.sub(r"\r\n", "\n", text).strip()
    if not cleaned:
        return []
    if len(cleaned) <= chunk_chars:
        return [cleaned]

    chunks: list[str] = []
    start = 0
    while start < len(cleaned):
        end = min(len(cleaned), start + chunk_chars)
        if end < len(cleaned):
            split_at = cleaned.rfind("\n\n", start, end)
            if split_at <= start:
                split_at = cleaned.rfind(" ", start, end)
            if split_at > start:
                end = split_at

        piece = cleaned[start:end].strip()
        if piece:
            chunks.append(piece)

        if end >= len(cleaned):
            break
        start = max(end - overlap_chars, start + 1)
    return chunks


def _extract_entities(chunk: str, document_id: str, chunk_id: str, chunk_index: int) -> list[dict[str, Any]]:
    """Extract lightweight keyword/proper-noun entities for Neo4j graph indexing."""
    terms = set(re.findall(r"\b[A-Z][A-Za-z0-9_-]{2,}\b", chunk))
    # Also include notable lowercase tech/policy keywords >= 5 chars (capped)
    words = [w.lower() for w in re.findall(r"\b[A-Za-z][A-Za-z0-9_-]{4,}\b", chunk)]
    for w in words[:8]:
        terms.add(w)

    entities: list[dict[str, Any]] = []
    for term in list(terms)[:12]:
        eid = hashlib.sha1(term.lower().encode("utf-8")).hexdigest()[:16]
        entities.append({
            "entity_id": f"ent-{eid}",
            "name": term,
            "entity_type": "CONCEPT",
            "document_id": document_id,
            "chunk_id": chunk_id,
            "content": chunk,
            "chunk_index": chunk_index,
        })
    return entities


async def ingest_document(
    document_id: str,
    title: str,
    file_path: str = "",
    mime_type: Optional[str] = None,
    source_id: str = "",
    content: Optional[str] = None,
    content_base64: Optional[str] = None,
    minio_bucket: Optional[str] = None,
    minio_object_key: Optional[str] = None,
) -> int:
    """Run extraction, chunking, embedding, and multi-store indexing for one document."""
    text = await extract_text(
        file_path=file_path,
        mime_type=mime_type,
        content=content,
        content_base64=content_base64,
        minio_bucket=minio_bucket,
        minio_object_key=minio_object_key,
    )
    if not text:
        raise ValueError(f"Extracted empty content for document_id={document_id}")

    raw_chunks = chunk_text(text)
    embeddings = await generate_embeddings_batch(raw_chunks)

    chunks: list[dict[str, Any]] = []
    entities: list[dict[str, Any]] = []
    for idx, (chunk_body, vec) in enumerate(zip(raw_chunks, embeddings)):
        chunk_id = f"{document_id}::chunk-{idx}"
        chunks.append({
            "chunk_id": chunk_id,
            "document_id": document_id,
            "title": title,
            "content": chunk_body,
            "chunk_index": idx,
            "token_count": max(1, len(chunk_body) // 4),
            "source_id": source_id,
            "file_path": file_path,
            "embedding": vec,
        })
        entities.extend(_extract_entities(chunk_body, document_id, chunk_id, idx))

    # Index into Milvus, Elasticsearch, and Neo4j (best-effort per store; log errors clearly)
    for store_name, fn in (
        ("Milvus", lambda: milvus_client.insert_chunks(chunks)),
        ("Elasticsearch", lambda: elasticsearch_client.index_chunks(chunks)),
        ("Neo4j", lambda: neo4j_client.store_entities(entities)),
    ):
        try:
            await fn()
        except Exception as e:
            logger.warning(f"{store_name} indexing skipped/failed for {document_id}: {e}")

    logger.info(f"Indexed document_id={document_id}, title='{title}', chunks={len(chunks)}")
    return len(chunks)

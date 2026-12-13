"""
Neo4j Client — Knowledge Graph

Entity-relationship storage and traversal for graph-based retrieval.
"""

import asyncio
import logging
import random
from typing import Any, Optional

from neo4j import AsyncGraphDatabase, AsyncDriver
from neo4j.exceptions import TransientError

from src.api.config import get_settings

logger = logging.getLogger(__name__)

_driver: Optional[AsyncDriver] = None


async def init_neo4j() -> None:
    """Initialize the Neo4j async driver and create constraints."""
    global _driver
    settings = get_settings()

    try:
        _driver = AsyncGraphDatabase.driver(
            settings.neo4j_uri,
            auth=(settings.neo4j_user, settings.neo4j_password),
            max_connection_pool_size=50,
        )

        await _driver.verify_connectivity()

        # Create constraints and indexes (retry on transient deadlock across workers)
        statements = [
            "CREATE CONSTRAINT entity_id_unique IF NOT EXISTS FOR (e:Entity) REQUIRE e.entity_id IS UNIQUE",
            "CREATE INDEX entity_type_index IF NOT EXISTS FOR (e:Entity) ON (e.entity_type)",
            "CREATE INDEX entity_name_index IF NOT EXISTS FOR (e:Entity) ON (e.name)",
            "CREATE INDEX chunk_doc_index IF NOT EXISTS FOR (c:Chunk) ON (c.document_id)",
            "CREATE FULLTEXT INDEX entity_name_fulltext IF NOT EXISTS FOR (e:Entity) ON EACH [e.name]",
        ]
        for attempt in range(5):
            try:
                async with _driver.session() as session:
                    for stmt in statements:
                        try:
                            await session.run(stmt)
                        except Exception as stmt_err:
                            if "EquivalentSchemaRuleAlreadyExists" in str(stmt_err) or "already exists" in str(stmt_err).lower():
                                continue
                            raise
                break
            except TransientError:
                if attempt == 4:
                    raise
                await asyncio.sleep(0.2 * (attempt + 1) + random.uniform(0, 0.2))

        logger.info("Neo4j initialized successfully")

    except Exception as e:
        logger.error(f"Neo4j initialization failed: {e}")
        raise


async def close_neo4j() -> None:
    """Close the Neo4j driver."""
    global _driver
    if _driver:
        await _driver.close()
        logger.info("Neo4j connection closed")


async def graph_search(
    query: str,
    authorized_doc_ids: set[str],
    top_k: int = 10,
) -> list[dict[str, Any]]:
    """
    Perform graph-based retrieval: find entities matching the query,
    then traverse relationships to find relevant chunks.

    Args:
        query: The search query.
        authorized_doc_ids: Set of authorized document IDs.
        top_k: Max results.

    Returns:
        List of relevant chunks from graph traversal.
    """
    if _driver is None:
        raise RuntimeError("Neo4j not initialized.")

    if not authorized_doc_ids:
        return []

    import re
    terms = re.findall(r"[A-Za-z0-9_-]{2,}", query or "")
    if not terms:
        return []
    lucene_query = " OR ".join(terms[:12])

    doc_id_list = list(authorized_doc_ids)

    async with _driver.session() as session:
        # Find entities matching the query, then traverse to chunks
        result = await session.run(
            """
            CALL db.index.fulltext.queryNodes('entity_name_fulltext', $search_query)
            YIELD node, score
            WITH node, score
            MATCH (node)-[:MENTIONED_IN]->(c:Chunk)
            WHERE c.document_id IN $doc_ids
            RETURN c.chunk_id AS chunk_id,
                   c.document_id AS document_id,
                   c.content AS content,
                   c.chunk_index AS chunk_index,
                   score AS relevance_score,
                   collect(node.name) AS related_entities
            ORDER BY score DESC
            LIMIT $top_k
            """,
            search_query=lucene_query,
            doc_ids=doc_id_list,
            top_k=top_k,
        )

        hits = []
        async for record in result:
            hits.append({
                "chunk_id": record["chunk_id"],
                "document_id": record["document_id"],
                "content": record["content"],
                "chunk_index": record["chunk_index"],
                "score": record["relevance_score"],
                "related_entities": record["related_entities"],
            })

    logger.debug(f"Graph search returned {len(hits)} results")
    return hits


async def store_entities(entities: list[dict[str, Any]]) -> int:
    """
    Store extracted entities and their relationships in Neo4j using batched UNWIND.
    """
    if _driver is None:
        raise RuntimeError("Neo4j not initialized.")
    if not entities:
        return 0

    batch_size = 500
    async with _driver.session() as session:
        for i in range(0, len(entities), batch_size):
            batch = entities[i:i + batch_size]

            await session.run(
                """
                UNWIND $batch AS ent
                MERGE (e:Entity {entity_id: ent.entity_id})
                SET e.name = ent.name,
                    e.entity_type = ent.entity_type,
                    e.updated_at = datetime()
                """,
                batch=batch,
            )

            chunk_links = [e for e in batch if "chunk_id" in e]
            if chunk_links:
                await session.run(
                    """
                    UNWIND $batch AS ent
                    MATCH (e:Entity {entity_id: ent.entity_id})
                    MERGE (c:Chunk {chunk_id: ent.chunk_id})
                    SET c.document_id = coalesce(ent.document_id, ""),
                        c.content = coalesce(ent.content, c.content),
                        c.chunk_index = coalesce(ent.chunk_index, 0)
                    MERGE (e)-[:MENTIONED_IN]->(c)
                    """,
                    batch=chunk_links,
                )

            rels = [
                {
                    "src_id": e["entity_id"],
                    "tgt_id": rel["target_id"],
                    "tgt_name": rel.get("target_name", ""),
                    "rel_type": rel.get("type", "RELATED_TO"),
                }
                for e in batch
                for rel in e.get("relationships", [])
            ]
            if rels:
                await session.run(
                    """
                    UNWIND $rels AS rel
                    MATCH (src:Entity {entity_id: rel.src_id})
                    MERGE (tgt:Entity {entity_id: rel.tgt_id})
                    SET tgt.name = rel.tgt_name
                    MERGE (src)-[:RELATED_TO {type: rel.rel_type}]->(tgt)
                    """,
                    rels=rels,
                )

    logger.info(f"Stored {len(entities)} entities in Neo4j")
    return len(entities)


async def delete_by_document_id(document_id: str) -> None:
    """Delete all chunks and orphan entities for a document."""
    if _driver is None:
        raise RuntimeError("Neo4j not initialized.")

    async with _driver.session() as session:
        await session.run(
            """
            MATCH (c:Chunk {document_id: $doc_id})
            DETACH DELETE c
            """,
            doc_id=document_id,
        )
    logger.info(f"Deleted graph data for document_id={document_id}")

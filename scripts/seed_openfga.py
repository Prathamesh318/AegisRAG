"""
OpenFGA Seeder Script

Seeds the OpenFGA store with:
1. The authorization model from rebac-gateway/src/main/resources/openfga-model.json
2. Test relationship tuples for development and testing

Usage: python scripts/seed_openfga.py
"""

import asyncio
import json
import logging
import os
from pathlib import Path
from typing import Any

import httpx

logging.basicConfig(level=logging.INFO, format="%(asctime)s | %(levelname)-8s | %(message)s")
logger = logging.getLogger(__name__)

ROOT_DIR = Path(__file__).resolve().parent.parent
MODEL_PATH = ROOT_DIR / "rebac-gateway" / "src" / "main" / "resources" / "openfga-model.json"
OPENFGA_API_URL = os.getenv("OPENFGA_API_URL", "http://localhost:8082").rstrip("/")
OPENFGA_STORE_ID = os.getenv("OPENFGA_STORE_ID", "").strip()

# ── Test Tuples ──────────────────────────────────────────────
# Creates a realistic enterprise permission scenario

TEST_TUPLES = [
    # === Group Memberships ===
    {"user": "user:alice", "relation": "member", "object": "group:engineering"},
    {"user": "user:bob", "relation": "member", "object": "group:engineering"},
    {"user": "user:charlie", "relation": "member", "object": "group:finance"},
    {"user": "user:dave", "relation": "member", "object": "group:finance"},
    {"user": "user:eve", "relation": "member", "object": "group:exec"},
    {"user": "user:alice", "relation": "admin", "object": "group:engineering"},

    # Nested groups: exec includes finance members
    {"user": "group:finance#member", "relation": "member", "object": "group:exec"},

    # === Folder Permissions ===
    {"user": "group:engineering#member", "relation": "owner", "object": "folder:engineering-docs"},
    {"user": "group:finance#member", "relation": "owner", "object": "folder:finance-docs"},
    {"user": "group:exec#member", "relation": "viewer", "object": "folder:finance-docs"},

    # Folder hierarchy
    {"user": "folder:engineering-docs", "relation": "parent", "object": "folder:api-specs"},

    # === Document Permissions (Direct) ===
    {"user": "user:alice", "relation": "owner", "object": "document:quarterly-report"},
    {"user": "user:bob", "relation": "viewer", "object": "document:quarterly-report"},

    # === Document Permissions (via Group) ===
    {"user": "group:engineering#member", "relation": "editor", "object": "document:api-spec-v2"},
    {"user": "group:engineering#member", "relation": "viewer", "object": "document:architecture-doc"},

    # === Document Permissions (via Folder Inheritance) ===
    {"user": "folder:finance-docs", "relation": "parent_folder", "object": "document:budget-2026"},
    {"user": "folder:finance-docs", "relation": "parent_folder", "object": "document:expense-policy"},
    {"user": "folder:api-specs", "relation": "parent_folder", "object": "document:rest-api-guide"},

    # === Standalone Documents ===
    {"user": "user:alice", "relation": "viewer", "object": "document:onboarding-guide"},
    {"user": "user:bob", "relation": "viewer", "object": "document:onboarding-guide"},
    {"user": "user:charlie", "relation": "viewer", "object": "document:onboarding-guide"},
    {"user": "user:dave", "relation": "viewer", "object": "document:onboarding-guide"},
    {"user": "user:eve", "relation": "viewer", "object": "document:onboarding-guide"},

    # === Access Exclusion ===
    {"user": "user:dave", "relation": "blocked", "object": "document:budget-2026"},
]


async def get_or_create_store(client: httpx.AsyncClient, name: str = "rebac-rag") -> str:
    if OPENFGA_STORE_ID:
        return OPENFGA_STORE_ID
    resp = await client.get(f"{OPENFGA_API_URL}/stores")
    resp.raise_for_status()
    for store in resp.json().get("stores", []):
        if store.get("name") == name:
            return store["id"]
    create_resp = await client.post(f"{OPENFGA_API_URL}/stores", json={"name": name})
    create_resp.raise_for_status()
    return create_resp.json()["id"]


async def write_authorization_model(client: httpx.AsyncClient, store_id: str) -> str:
    model: dict[str, Any] = json.loads(MODEL_PATH.read_text(encoding="utf-8"))
    resp = await client.post(f"{OPENFGA_API_URL}/stores/{store_id}/authorization-models", json=model)
    resp.raise_for_status()
    return resp.json()["authorization_model_id"]


async def write_tuples(client: httpx.AsyncClient, store_id: str, tuples: list[dict[str, str]]) -> None:
    resp = await client.post(
        f"{OPENFGA_API_URL}/stores/{store_id}/write",
        json={"writes": {"tuple_keys": tuples, "on_duplicate": "ignore"}},
    )
    resp.raise_for_status()


async def check(client: httpx.AsyncClient, store_id: str, model_id: str, user: str, relation: str, obj: str) -> bool:
    resp = await client.post(
        f"{OPENFGA_API_URL}/stores/{store_id}/check",
        json={
            "tuple_key": {"user": user, "relation": relation, "object": obj},
            "authorization_model_id": model_id,
        },
    )
    resp.raise_for_status()
    return bool(resp.json().get("allowed", False))


async def list_objects(client: httpx.AsyncClient, store_id: str, model_id: str, user: str, relation: str, obj_type: str) -> list[str]:
    resp = await client.post(
        f"{OPENFGA_API_URL}/stores/{store_id}/list-objects",
        json={
            "user": user,
            "relation": relation,
            "type": obj_type,
            "authorization_model_id": model_id,
        },
    )
    resp.raise_for_status()
    return resp.json().get("objects", [])


async def main() -> None:
    """Seed OpenFGA with authorization model and test tuples."""
    logger.info("=" * 60)
    logger.info("OpenFGA Seeder — Starting")
    logger.info("=" * 60)

    async with httpx.AsyncClient(timeout=10.0) as client:
        store_id = await get_or_create_store(client, "rebac-rag")
        logger.info(f"Store ID: {store_id}")

        model_id = await write_authorization_model(client, store_id)
        logger.info(f"Model ID: {model_id}")

        batch_size = 10
        for i in range(0, len(TEST_TUPLES), batch_size):
            batch = TEST_TUPLES[i:i + batch_size]
            await write_tuples(client, store_id, batch)
            logger.info(f"  Written tuples {i + 1}–{min(i + batch_size, len(TEST_TUPLES))}")

        logger.info(f"Total tuples written: {len(TEST_TUPLES)}")
        logger.info("")
        logger.info("Validating access patterns:")
        logger.info("-" * 40)

        validations = [
            ("user:alice", "can_view", "document:quarterly-report", True, "Alice owns the quarterly report"),
            ("user:bob", "can_view", "document:quarterly-report", True, "Bob is a direct viewer"),
            ("user:charlie", "can_view", "document:quarterly-report", False, "Charlie has no access"),
            ("user:alice", "can_view", "document:api-spec-v2", True, "Alice is in engineering group (editor)"),
            ("user:charlie", "can_view", "document:budget-2026", True, "Charlie can view via finance→folder inheritance"),
            ("user:dave", "can_view", "document:budget-2026", False, "Dave is BLOCKED despite being in finance"),
            ("user:eve", "can_view", "document:budget-2026", True, "Eve can view via exec→finance→folder inheritance"),
        ]

        all_passed = True
        for user, relation, obj, expected, description in validations:
            result = await check(client, store_id, model_id, user, relation, obj)
            status = "✅" if result == expected else "❌"
            if result != expected:
                all_passed = False
            logger.info(f"  {status} {description}")
            logger.info(f"     check({user}, {relation}, {obj}) = {result} (expected: {expected})")

        logger.info("")
        if all_passed:
            logger.info("✅ All validations passed!")
        else:
            logger.error("❌ Some validations FAILED — check the authorization model")

        alice_docs = await list_objects(client, store_id, model_id, "user:alice", "can_view", "document")
        logger.info(f"\nAlice can view: {alice_docs}")

    logger.info("")
    logger.info("=" * 60)
    logger.info("OpenFGA Seeder — Complete")
    logger.info("=" * 60)


if __name__ == "__main__":
    asyncio.run(main())

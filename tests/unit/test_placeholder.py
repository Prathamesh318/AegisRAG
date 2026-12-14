"""
Placeholder test to verify pytest works with rag-engine settings.
"""

import sys
from pathlib import Path

import pytest


@pytest.mark.unit
def test_placeholder() -> None:
    """Ensure the test framework is working."""
    assert True


@pytest.mark.unit
def test_settings_load() -> None:
    """Ensure rag-engine settings can be loaded."""
    rag_engine_dir = str(Path(__file__).resolve().parents[2] / "rag-engine")
    if rag_engine_dir not in sys.path:
        sys.path.insert(0, rag_engine_dir)

    from src.api.config import Settings

    settings = Settings(
        milvus_host="localhost",
        elasticsearch_url="http://localhost:9200",
        openai_api_key="test-key",
    )
    assert settings.service_name == "rag-engine"
    assert settings.milvus_port == 19530

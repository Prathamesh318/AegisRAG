"""
Configuration for the RAG Engine service.
All settings are loaded from environment variables.
"""

from functools import lru_cache
from pydantic_settings import BaseSettings


class Settings(BaseSettings):
    """RAG Engine configuration loaded from environment variables."""

    # ── Service ──
    environment: str = "development"
    service_name: str = "rag-engine"
    log_level: str = "INFO"

    # ── Milvus ──
    milvus_host: str = "localhost"
    milvus_port: int = 19530
    milvus_collection: str = "rag_embeddings"

    # ── Elasticsearch ──
    elasticsearch_url: str = "http://localhost:9200"
    elasticsearch_index: str = "rag_chunks"

    # ── Neo4j ──
    neo4j_uri: str = "bolt://localhost:7687"
    neo4j_user: str = "neo4j"
    neo4j_password: str = "changeme_neo4j_password"

    # ── Redis (query cache) ──
    redis_url: str = "redis://localhost:6379/1"

    # ── RabbitMQ ──
    rabbitmq_url: str = "amqp://guest:guest@localhost:5672/"
    ingestion_queue: str = "ingestion.documents"

    # ── LLM ──
    openai_api_key: str = ""
    openai_base_url: str = ""
    openai_model: str = "gpt-4o"
    openai_embedding_model: str = "text-embedding-3-large"
    embedding_dimensions: int = 3072

    # ── Cohere (Re-Ranking) ──
    cohere_api_key: str = ""
    cohere_rerank_model: str = "rerank-english-v3.0"

    # ── Spring Boot Gateway (callback) ──
    gateway_base_url: str = "http://localhost:8080"

    # ── MinIO Object Storage ──
    minio_endpoint: str = "http://milvus-minio:9000"
    minio_access_key: str = "minioadmin"
    minio_secret_key: str = "minioadmin"
    minio_bucket: str = "rag-documents"

    # ── Observability ──
    otlp_endpoint: str = "http://localhost:4317"

    class Config:
        env_file = ".env"
        env_file_encoding = "utf-8"
        extra = "ignore"


@lru_cache()
def get_settings() -> Settings:
    return Settings()

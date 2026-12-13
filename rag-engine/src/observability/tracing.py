"""
OpenTelemetry Tracing Setup for the RAG Engine.

Configures distributed tracing with OTLP export to Jaeger.
Auto-instruments FastAPI, httpx, and Redis.

Propagates W3C traceparent headers from the Spring Boot gateway
for unified distributed traces across Java and Python services.
"""

import logging
from typing import Any

from src.api.config import get_settings

logger = logging.getLogger(__name__)


def init_tracing(app: Any) -> None:
    """
    Initialize OpenTelemetry tracing for the RAG Engine.

    Configures OTLP gRPC exporter and auto-instruments FastAPI + HTTP clients.
    The Spring Boot gateway sends W3C traceparent headers which are automatically
    propagated by the OTel instrumentation.
    """
    settings = get_settings()

    try:
        from opentelemetry import trace
        from opentelemetry.sdk.trace import TracerProvider
        from opentelemetry.sdk.trace.export import BatchSpanProcessor
        from opentelemetry.sdk.resources import Resource
        from opentelemetry.exporter.otlp.proto.grpc.trace_exporter import OTLPSpanExporter
        from opentelemetry.instrumentation.fastapi import FastAPIInstrumentor

        # Create resource with service name
        resource = Resource.create({
            "service.name": settings.service_name,
            "service.version": "0.1.0",
            "deployment.environment": settings.environment,
        })

        # Create tracer provider
        provider = TracerProvider(resource=resource)

        # Configure OTLP gRPC exporter
        otlp_exporter = OTLPSpanExporter(
            endpoint=settings.otlp_endpoint,
            insecure=True,
        )
        provider.add_span_processor(BatchSpanProcessor(otlp_exporter))

        # Set as global tracer provider
        trace.set_tracer_provider(provider)

        # Auto-instrument FastAPI (propagates W3C traceparent)
        FastAPIInstrumentor.instrument_app(app)

        # Auto-instrument httpx (for LLM API calls)
        try:
            from opentelemetry.instrumentation.httpx import HTTPXClientInstrumentor
            HTTPXClientInstrumentor().instrument()
        except ImportError:
            pass

        # Auto-instrument Redis
        try:
            from opentelemetry.instrumentation.redis import RedisInstrumentor
            RedisInstrumentor().instrument()
        except ImportError:
            pass

        logger.info(f"OpenTelemetry tracing initialized (exporter: {settings.otlp_endpoint})")

    except Exception as e:
        logger.warning(f"OpenTelemetry initialization failed (tracing disabled): {e}")


def get_tracer(name: str = "rag-engine") -> Any:
    """Get a tracer instance for creating custom spans."""
    try:
        from opentelemetry import trace
        return trace.get_tracer(name)
    except ImportError:
        return None

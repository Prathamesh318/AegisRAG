# ============================================================
# RAG Engine — Python Dockerfile (Multi-Stage)
# ============================================================

# ── Stage 1: Build ──
FROM python:3.12-slim AS builder
WORKDIR /build

# Install build dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential \
    && rm -rf /var/lib/apt/lists/*

# Use a virtual environment so multi-step pip installs see previously installed CPU wheels
RUN python -m venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"

# Copy and install Python dependencies (use CPU PyTorch wheels to avoid 3GB+ CUDA downloads)
COPY pyproject.toml .
RUN pip install --no-cache-dir --default-timeout=120 --retries=5 \
    --index-url https://download.pytorch.org/whl/cpu torch torchvision
RUN pip install --no-cache-dir --default-timeout=120 --retries=5 .

# ── Stage 2: Runtime ──
FROM python:3.12-slim
WORKDIR /app

# Security: run as non-root
RUN groupadd --system appgroup && useradd --system --gid appgroup appuser

# Install runtime system dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    libmagic1 \
    && rm -rf /var/lib/apt/lists/*

# Copy installed virtual environment
COPY --from=builder /opt/venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"

# Copy application source
COPY src/ src/

# Health check
HEALTHCHECK --interval=30s --timeout=10s --retries=3 \
    CMD curl -f http://localhost:8000/health || exit 1

USER appuser

EXPOSE 8000

CMD ["uvicorn", "src.api.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "4"]

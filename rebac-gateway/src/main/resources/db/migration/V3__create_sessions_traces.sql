-- ============================================================
-- V3: Query Sessions and Query Traces
-- ============================================================

CREATE TABLE query_sessions (
    session_id VARCHAR(64)  PRIMARY KEY,
    user_id    VARCHAR(64)  NOT NULL,
    started_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ended_at   TIMESTAMPTZ,
    status     VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE'
);

CREATE INDEX idx_qs_user ON query_sessions(user_id);
CREATE INDEX idx_qs_status ON query_sessions(status);

-- ──────────────────────────────────────────────────────────────

CREATE TABLE query_traces (
    trace_id           VARCHAR(64)  PRIMARY KEY,
    session_id         VARCHAR(64),
    user_id            VARCHAR(64)  NOT NULL,
    original_query     TEXT         NOT NULL,
    rewritten_query    TEXT,
    authorized_doc_ids JSONB,
    retrieved_chunk_ids JSONB,
    reranked_chunk_ids JSONB,
    llm_response       TEXT,
    citations          JSONB,
    latency_ms         DOUBLE PRECISION,
    eval_scores        JSONB,
    retrieval_strategy VARCHAR(32),
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_qt_session ON query_traces(session_id);
CREATE INDEX idx_qt_created ON query_traces(created_at);

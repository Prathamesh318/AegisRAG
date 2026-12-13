-- ============================================================
-- V2: Data Sources, Documents, and Document Permissions
-- ============================================================

CREATE TABLE data_sources (
    source_id         VARCHAR(64)  PRIMARY KEY,
    name              VARCHAR(255) NOT NULL,
    source_type       VARCHAR(32)  NOT NULL,
    connection_config TEXT,
    sync_schedule     VARCHAR(64),
    last_synced       TIMESTAMPTZ,
    status            VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- ──────────────────────────────────────────────────────────────

CREATE TABLE documents (
    document_id        VARCHAR(64)  PRIMARY KEY,
    source_id          VARCHAR(64)  REFERENCES data_sources(source_id),
    source_document_id VARCHAR(512),
    title              VARCHAR(512) NOT NULL,
    mime_type          VARCHAR(128),
    file_path          VARCHAR(1024),
    version            INTEGER      NOT NULL DEFAULT 1,
    content_hash       VARCHAR(64),
    source_created_at  TIMESTAMPTZ,
    source_modified_at TIMESTAMPTZ,
    ingested_at        TIMESTAMPTZ,
    ingestion_status   VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    chunk_count        INTEGER      DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_documents_source ON documents(source_id);
CREATE INDEX idx_documents_status ON documents(ingestion_status);
CREATE INDEX idx_documents_content_hash ON documents(content_hash);

-- ──────────────────────────────────────────────────────────────

CREATE TABLE document_permissions (
    permission_id VARCHAR(64)  PRIMARY KEY,
    document_id   VARCHAR(64)  NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
    subject_type  VARCHAR(32)  NOT NULL,
    subject_id    VARCHAR(64)  NOT NULL,
    relation      VARCHAR(32)  NOT NULL,
    source        VARCHAR(32)  NOT NULL DEFAULT 'SYNCED',
    synced_at     TIMESTAMPTZ  DEFAULT now()
);

CREATE INDEX idx_dp_document ON document_permissions(document_id);
CREATE INDEX idx_dp_subject ON document_permissions(subject_type, subject_id);

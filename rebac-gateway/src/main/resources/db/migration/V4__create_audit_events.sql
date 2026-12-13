-- ============================================================
-- V4: Audit Events (Append-Only)
-- ============================================================

CREATE TABLE audit_events (
    event_id      VARCHAR(64)  PRIMARY KEY,
    event_type    VARCHAR(64)  NOT NULL,
    actor_id      VARCHAR(64)  NOT NULL,
    actor_type    VARCHAR(32)  NOT NULL,
    resource_type VARCHAR(64),
    resource_id   VARCHAR(64),
    action        VARCHAR(128) NOT NULL,
    decision      VARCHAR(16),
    reason        VARCHAR(512),
    context       JSONB,
    timestamp     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_ae_actor ON audit_events(actor_id);
CREATE INDEX idx_ae_resource ON audit_events(resource_type, resource_id);
CREATE INDEX idx_ae_type ON audit_events(event_type);
CREATE INDEX idx_ae_timestamp ON audit_events(timestamp);

-- Prevent UPDATE and DELETE on audit_events for compliance.
-- This is enforced at the application layer (repository has no delete/update).
-- For additional safety, a database trigger can be added:
CREATE OR REPLACE FUNCTION prevent_audit_modification()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Audit events are immutable — UPDATE and DELETE are not allowed';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER audit_events_immutable_update
    BEFORE UPDATE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_modification();

CREATE TRIGGER audit_events_immutable_delete
    BEFORE DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_modification();

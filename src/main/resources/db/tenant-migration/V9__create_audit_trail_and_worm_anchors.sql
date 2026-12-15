INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'audit_trail' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'audit_trail');
INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'audit_worm_anchor'
    WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'audit_worm_anchor');

CREATE TABLE IF NOT EXISTS audit_events (
    audit_record_id UUID PRIMARY KEY,
    sequence_number BIGINT NOT NULL UNIQUE,
    event_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id VARCHAR(128) NOT NULL,
    actor_type VARCHAR(64) NOT NULL,
    actor_ref VARCHAR(128) NOT NULL,
    subject_ref VARCHAR(128),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    payload_digest_sha256 VARCHAR(64) NOT NULL,
    hash_algorithm VARCHAR(16) NOT NULL,
    prev_hash VARCHAR(64) NOT NULL,
    record_hash VARCHAR(64) NOT NULL,
    retention_until TIMESTAMP WITH TIME ZONE NOT NULL,
    correlation_id VARCHAR(128) NOT NULL,
    worm_anchor_date DATE,
    worm_daily_root_hash VARCHAR(64),
    worm_object_uri VARCHAR(512),
    worm_anchored_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_audit_events_seq
    ON audit_events (sequence_number ASC);

CREATE INDEX IF NOT EXISTS idx_audit_events_subject_seq
    ON audit_events (subject_ref, sequence_number DESC);

CREATE INDEX IF NOT EXISTS idx_audit_events_occurred
    ON audit_events (occurred_at, sequence_number ASC);

CREATE TABLE IF NOT EXISTS audit_worm_anchors (
    anchor_date DATE PRIMARY KEY,
    anchor_id UUID NOT NULL UNIQUE,
    daily_root_hash VARCHAR(64) NOT NULL,
    worm_object_uri VARCHAR(512) NOT NULL,
    anchored_record_count BIGINT NOT NULL,
    first_sequence_number BIGINT NOT NULL,
    last_sequence_number BIGINT NOT NULL,
    anchored_by VARCHAR(128) NOT NULL,
    anchored_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_anchor_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    anchor_date DATE NOT NULL
);

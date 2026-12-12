CREATE TABLE IF NOT EXISTS tenant_write_locks (
    lock_scope VARCHAR(64) PRIMARY KEY
);
INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'decision_audit' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'decision_audit');
INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'propagation' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'propagation');

CREATE SEQUENCE IF NOT EXISTS seq_consent_notices_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_consent_grants_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_grant_revocation_events_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_rights_requests_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_propagation_tasks_created START WITH 1 INCREMENT BY 1;

CREATE TABLE IF NOT EXISTS roaming_hubs (
    hub_id VARCHAR(128) PRIMARY KEY,
    display_name VARCHAR(255) NOT NULL,
    jurisdiction_country VARCHAR(2) NOT NULL,
    active BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS consent_purposes (
    purpose_code VARCHAR(128) PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    description TEXT NOT NULL,
    data_categories_json TEXT NOT NULL,
    default_legal_basis VARCHAR(128) NOT NULL,
    notice_version VARCHAR(64) NOT NULL,
    notice_content_hash VARCHAR(128) NOT NULL,
    active BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS safeguard_records (
    hub_id VARCHAR(128) PRIMARY KEY,
    safeguard_id UUID NOT NULL UNIQUE,
    jurisdiction_country VARCHAR(2) NOT NULL,
    mechanism VARCHAR(64) NOT NULL,
    contract_reference VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL,
    signed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    kvkk_notified_at TIMESTAMP WITH TIME ZONE,
    effective_from TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE IF NOT EXISTS consent_notices (
    notice_id UUID PRIMARY KEY,
    purpose_code VARCHAR(128) NOT NULL,
    notice_version VARCHAR(64) NOT NULL,
    language VARCHAR(32) NOT NULL,
    title VARCHAR(255) NOT NULL,
    content TEXT NOT NULL,
    content_hash VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    published_by VARCHAR(255) NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_consent_notices_purpose_lang_status
    ON consent_notices (purpose_code, language, status, created_sequence DESC);

CREATE TABLE IF NOT EXISTS notice_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    notice_id UUID NOT NULL
);

CREATE TABLE IF NOT EXISTS consent_grants (
    grant_id UUID PRIMARY KEY,
    version INTEGER NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    hub_id VARCHAR(128) NOT NULL,
    purpose_code VARCHAR(128) NOT NULL,
    data_categories_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    legal_basis VARCHAR(128) NOT NULL,
    notice_version VARCHAR(64) NOT NULL,
    notice_content_hash VARCHAR(128) NOT NULL,
    safeguard_id UUID NOT NULL,
    safeguard_mechanism VARCHAR(64) NOT NULL,
    source VARCHAR(64) NOT NULL,
    collection_method VARCHAR(64) NOT NULL,
    language VARCHAR(32) NOT NULL,
    latest_receipt_id UUID NOT NULL,
    granted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason VARCHAR(64),
    revocation_detail TEXT,
    revoked_by VARCHAR(255),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_hub_purpose
    ON consent_grants (driver_ref, hub_id, purpose_code, created_sequence DESC);

CREATE TABLE IF NOT EXISTS grant_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    grant_id UUID NOT NULL
);

CREATE TABLE IF NOT EXISTS grant_revocation_events (
    event_id UUID PRIMARY KEY,
    grant_id UUID NOT NULL,
    version INTEGER NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    hub_id VARCHAR(128) NOT NULL,
    purpose_code VARCHAR(128) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    initiated_by VARCHAR(255) NOT NULL,
    receipt_id UUID NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    propagation_deadline_at TIMESTAMP WITH TIME ZONE NOT NULL,
    correlation_id VARCHAR(255),
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_grant_revocation_events_seq
    ON grant_revocation_events (created_sequence ASC);

CREATE TABLE IF NOT EXISTS consent_receipts (
    receipt_id UUID PRIMARY KEY,
    grant_id UUID NOT NULL,
    version INTEGER NOT NULL,
    status VARCHAR(32) NOT NULL,
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
    receipt_json TEXT NOT NULL,
    CONSTRAINT uq_consent_receipts_grant_version UNIQUE (grant_id, version)
);

CREATE TABLE IF NOT EXISTS decision_audit_records (
    audit_record_id UUID PRIMARY KEY,
    sequence_number BIGINT NOT NULL UNIQUE,
    decision_id UUID NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    hub_id VARCHAR(128) NOT NULL,
    purpose_code VARCHAR(128) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    grant_id UUID,
    safeguard_id UUID,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    payload_digest_sha256 VARCHAR(64) NOT NULL,
    prev_hash VARCHAR(64) NOT NULL,
    record_hash VARCHAR(64) NOT NULL,
    correlation_id VARCHAR(255)
);

CREATE TABLE IF NOT EXISTS rights_requests (
    request_id UUID PRIMARY KEY,
    version INTEGER NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    right_type VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    target_grant_ids_json TEXT NOT NULL,
    revoked_grant_ids_json TEXT NOT NULL,
    reason TEXT,
    preferred_language VARCHAR(32) NOT NULL,
    channel VARCHAR(64) NOT NULL,
    handled_by VARCHAR(255),
    resolution_summary TEXT,
    submitted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    target_due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    legal_due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resolved_at TIMESTAMP WITH TIME ZONE,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_rights_requests_seq
    ON rights_requests (created_sequence DESC);

CREATE TABLE IF NOT EXISTS rights_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    request_id UUID NOT NULL
);

CREATE TABLE IF NOT EXISTS propagation_tasks (
    task_id UUID PRIMARY KEY,
    grant_id UUID NOT NULL,
    revocation_event_id UUID NOT NULL,
    grant_version INTEGER NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    hub_id VARCHAR(128) NOT NULL,
    purpose_code VARCHAR(128) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempt_count INTEGER NOT NULL,
    max_attempts INTEGER NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_attempt_at TIMESTAMP WITH TIME ZONE,
    delivered_at TIMESTAMP WITH TIME ZONE,
    last_error TEXT,
    hub_ack_reference VARCHAR(255),
    correlation_id VARCHAR(255),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    escalated BOOLEAN NOT NULL DEFAULT FALSE,
    escalated_at TIMESTAMP WITH TIME ZONE,
    escalation_reason TEXT,
    next_attempt_at TIMESTAMP WITH TIME ZONE,
    created_sequence BIGINT NOT NULL UNIQUE,
    CONSTRAINT uq_propagation_tasks_grant_version_hub UNIQUE (grant_id, grant_version, hub_id)
);

CREATE INDEX IF NOT EXISTS idx_propagation_tasks_seq
    ON propagation_tasks (created_sequence ASC);

CREATE INDEX IF NOT EXISTS idx_propagation_tasks_sibling
    ON propagation_tasks (driver_ref, purpose_code, hub_id, correlation_id, created_sequence);

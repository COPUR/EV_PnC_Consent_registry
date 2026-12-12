INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'mandate' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'mandate');

CREATE SEQUENCE IF NOT EXISTS seq_agent_mandates_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_mcp_tool_audit_created START WITH 1 INCREMENT BY 1;

CREATE TABLE IF NOT EXISTS agent_mandates (
    mandate_id UUID PRIMARY KEY,
    agent_id VARCHAR(128) NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    vehicle_id VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    scopes_json TEXT NOT NULL,
    per_tx_cap_minor BIGINT NOT NULL,
    daily_cap_minor BIGINT NOT NULL,
    monthly_cap_minor BIGINT NOT NULL,
    currency VARCHAR(8) NOT NULL,
    allowed_counterparties_json TEXT NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE TABLE IF NOT EXISTS agent_kill_switches (
    agent_id VARCHAR(128) PRIMARY KEY,
    enabled BOOLEAN NOT NULL,
    reason TEXT,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS mandate_spend_ledger (
    ledger_key VARCHAR(128) PRIMARY KEY,
    mandate_id UUID NOT NULL,
    vehicle_id VARCHAR(128) NOT NULL,
    period_key VARCHAR(32) NOT NULL,
    spent_minor BIGINT NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS mandate_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    mandate_id UUID NOT NULL,
    response_json TEXT
);

CREATE TABLE IF NOT EXISTS mcp_tool_audit_log (
    audit_id UUID PRIMARY KEY,
    mandate_id UUID NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    consent_id UUID,
    counterparty_id VARCHAR(128) NOT NULL,
    amount_minor BIGINT NOT NULL,
    dry_run BOOLEAN NOT NULL,
    traceparent VARCHAR(64),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

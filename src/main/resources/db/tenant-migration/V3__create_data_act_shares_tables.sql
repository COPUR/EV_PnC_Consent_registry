INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'data_act' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'data_act');

CREATE SEQUENCE IF NOT EXISTS seq_data_act_shares_created START WITH 1 INCREMENT BY 1;
CREATE SEQUENCE IF NOT EXISTS seq_data_act_access_created START WITH 1 INCREMENT BY 1;

CREATE TABLE IF NOT EXISTS data_act_shares (
    share_id UUID PRIMARY KEY,
    driver_ref VARCHAR(255) NOT NULL,
    vehicle_id VARCHAR(128) NOT NULL,
    recipient_id VARCHAR(128) NOT NULL,
    recipient_name VARCHAR(255) NOT NULL,
    hub_id VARCHAR(128) NOT NULL,
    purpose_code VARCHAR(128) NOT NULL,
    grant_id UUID NOT NULL,
    mandate_id UUID,
    data_categories_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    human_confirmed BOOLEAN NOT NULL,
    confirmed_by VARCHAR(255),
    confirmed_at TIMESTAMP WITH TIME ZONE,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason TEXT,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_data_act_shares_driver_seq
    ON data_act_shares (driver_ref, created_sequence DESC);

CREATE TABLE IF NOT EXISTS data_act_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    share_id UUID NOT NULL,
    response_json TEXT
);

CREATE TABLE IF NOT EXISTS data_act_access_log (
    access_id UUID PRIMARY KEY,
    share_id UUID NOT NULL,
    recipient_id VARCHAR(128) NOT NULL,
    driver_ref VARCHAR(255) NOT NULL,
    vehicle_id VARCHAR(128) NOT NULL,
    grant_id UUID NOT NULL,
    granted_categories_json TEXT NOT NULL,
    traceparent VARCHAR(64),
    accessed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

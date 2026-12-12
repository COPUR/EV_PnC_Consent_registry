INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'eudi' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'eudi');

CREATE SEQUENCE IF NOT EXISTS seq_eudi_pid_bindings_created START WITH 1 INCREMENT BY 1;

CREATE TABLE IF NOT EXISTS trusted_pid_issuers (
    issuer_id VARCHAR(128) PRIMARY KEY,
    display_name VARCHAR(255) NOT NULL,
    public_jwk_json TEXT NOT NULL,
    jwk_thumbprint VARCHAR(128) NOT NULL,
    assurance_level VARCHAR(32) NOT NULL,
    active BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS eudi_pid_bindings (
    binding_id UUID PRIMARY KEY,
    driver_ref VARCHAR(128) NOT NULL,
    emaid VARCHAR(64) NOT NULL,
    pid_issuer_id VARCHAR(128) NOT NULL,
    pid_credential_hash VARCHAR(128) NOT NULL,
    holder_jwk_thumbprint VARCHAR(128) NOT NULL,
    assurance_level VARCHAR(32) NOT NULL,
    legal_basis VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    rejection_reason_code VARCHAR(64),
    mandate_id UUID,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revocation_reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_sequence BIGINT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_eudi_pid_bindings_driver_seq
    ON eudi_pid_bindings (driver_ref, created_sequence DESC);

CREATE TABLE IF NOT EXISTS eudi_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    binding_id UUID NOT NULL,
    rejected BOOLEAN NOT NULL,
    rejection_error_kind VARCHAR(32),
    rejection_code VARCHAR(64),
    rejection_message TEXT,
    response_json TEXT
);

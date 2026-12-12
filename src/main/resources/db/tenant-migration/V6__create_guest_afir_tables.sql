INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'guest_afir' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'guest_afir');

CREATE TABLE IF NOT EXISTS guest_afir_channels (
    evse_uid VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    unit_price_per_kwh NUMERIC(12, 4) NOT NULL,
    currency VARCHAR(8) NOT NULL,
    session_fee NUMERIC(12, 2) NOT NULL,
    vat_included BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS guest_afir_quotes (
    quote_id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    evse_uid VARCHAR(64) NOT NULL,
    unit_price_per_kwh NUMERIC(12, 4) NOT NULL,
    session_fee NUMERIC(12, 2) NOT NULL,
    max_amount NUMERIC(12, 2) NOT NULL,
    currency VARCHAR(8) NOT NULL,
    vat_included BOOLEAN NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS guest_afir_preauths (
    preauth_id UUID PRIMARY KEY,
    quote_id UUID NOT NULL,
    tenant_id VARCHAR(64) NOT NULL,
    evse_uid VARCHAR(64) NOT NULL,
    payment_id VARCHAR(64) NOT NULL,
    payment_method VARCHAR(32) NOT NULL,
    authorized_amount NUMERIC(12, 2) NOT NULL,
    captured_amount NUMERIC(12, 2) NOT NULL,
    currency VARCHAR(8) NOT NULL,
    status VARCHAR(32) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS guest_afir_idempotency (
    scope_key VARCHAR(160) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    fingerprint TEXT NOT NULL,
    response_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (scope_key, idempotency_key)
);

INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'wallet_caps' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'wallet_caps');

CREATE TABLE IF NOT EXISTS driver_wallet_caps (
    wallet_id VARCHAR(128) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    driver_ref VARCHAR(128) NOT NULL,
    ema_id VARCHAR(64) NOT NULL,
    currency VARCHAR(8) NOT NULL,
    per_session_cap_aed NUMERIC(12, 2) NOT NULL,
    monthly_cap_aed NUMERIC(12, 2) NOT NULL,
    auto_charge_enabled BOOLEAN NOT NULL,
    version INTEGER NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS wallet_cap_idempotency (
    wallet_id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    fingerprint TEXT NOT NULL,
    response_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (wallet_id, idempotency_key)
);

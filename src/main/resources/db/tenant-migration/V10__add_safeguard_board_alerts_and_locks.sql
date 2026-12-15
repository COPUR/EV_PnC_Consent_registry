ALTER TABLE safeguard_records
    ADD COLUMN IF NOT EXISTS board_notification_reference VARCHAR(128);

INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'safeguard_notify'
    WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'safeguard_notify');

CREATE TABLE IF NOT EXISTS safeguard_notify_idempotency_entries (
    scoped_key VARCHAR(255) PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    hub_id VARCHAR(128) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_safeguard_records_alert_expiry
    ON safeguard_records (status, expires_at ASC, signed_at ASC, hub_id ASC);

CREATE INDEX IF NOT EXISTS idx_safeguard_records_alert_notify
    ON safeguard_records (mechanism, kvkk_notified_at, status);

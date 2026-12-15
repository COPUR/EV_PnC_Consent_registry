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

CREATE INDEX IF NOT EXISTS idx_safeguard_records_status_updated
    ON safeguard_records (status, updated_at DESC, hub_id ASC);

CREATE INDEX IF NOT EXISTS idx_safeguard_records_expires_at
    ON safeguard_records (expires_at);

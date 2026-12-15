ALTER TABLE consent_notices
    ADD COLUMN IF NOT EXISTS material_change BOOLEAN NOT NULL DEFAULT FALSE;

INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'grant_reconfirm' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'grant_reconfirm');
INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'notice_publish' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'notice_publish');

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_seq
    ON consent_grants (driver_ref, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_status_seq
    ON consent_grants (driver_ref, status, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_rights_requests_driver_seq
    ON rights_requests (driver_ref, created_sequence DESC);

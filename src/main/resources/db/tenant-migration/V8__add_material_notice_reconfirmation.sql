ALTER TABLE consent_notices
    ADD COLUMN IF NOT EXISTS material_change BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_seq
    ON consent_grants (driver_ref, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_status_seq
    ON consent_grants (driver_ref, status, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_rights_requests_driver_seq
    ON rights_requests (driver_ref, created_sequence DESC);

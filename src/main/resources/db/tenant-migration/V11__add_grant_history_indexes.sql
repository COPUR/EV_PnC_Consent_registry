CREATE INDEX IF NOT EXISTS idx_consent_grants_hub_seq
    ON consent_grants (hub_id, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_consent_grants_driver_hub_seq
    ON consent_grants (driver_ref, hub_id, created_sequence DESC);

CREATE INDEX IF NOT EXISTS idx_grant_revocation_events_grant_seq
    ON grant_revocation_events (grant_id, created_sequence ASC);

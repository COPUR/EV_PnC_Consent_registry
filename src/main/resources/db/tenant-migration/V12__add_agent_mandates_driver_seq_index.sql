CREATE INDEX IF NOT EXISTS idx_agent_mandates_driver_seq
    ON agent_mandates (driver_ref, created_sequence DESC);

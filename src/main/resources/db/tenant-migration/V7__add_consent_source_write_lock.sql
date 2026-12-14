INSERT INTO tenant_write_locks (lock_scope)
    SELECT 'consent_source' WHERE NOT EXISTS (SELECT 1 FROM tenant_write_locks WHERE lock_scope = 'consent_source');

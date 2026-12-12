SELECT pg_advisory_xact_lock(748291043);

ALTER TABLE public.consent_outbox_events
    DROP CONSTRAINT IF EXISTS consent_outbox_events_aggregate_type_check;

ALTER TABLE public.consent_outbox_events
    ADD CONSTRAINT consent_outbox_events_aggregate_type_check
    CHECK (aggregate_type IN (
        'CONSENT_GRANT', 'CONSENT_DECISION', 'PROPAGATION_TASK',
        'SAFEGUARD', 'CONSENT_NOTICE', 'RIGHTS_REQUEST'
    ));

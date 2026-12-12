SELECT pg_advisory_xact_lock(748291043);

CREATE TABLE IF NOT EXISTS public.consent_outbox_events (
    outbox_id UUID PRIMARY KEY,
    sequence_no BIGSERIAL NOT NULL,
    producer_service VARCHAR(64) NOT NULL
        CHECK (producer_service IN ('consent-registry', 'consent-decision')),
    tenant_id VARCHAR(64) NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL
        CHECK (aggregate_type IN ('CONSENT_GRANT', 'CONSENT_DECISION', 'PROPAGATION_TASK')),
    aggregate_id UUID NOT NULL,
    aggregate_version BIGINT NOT NULL DEFAULT 1 CHECK (aggregate_version >= 1),
    driver_ref VARCHAR(128),
    event_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    topic VARCHAR(128) NOT NULL,
    partition_key VARCHAR(256) NOT NULL,
    payload_json JSONB NOT NULL,
    headers_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    correlation_id VARCHAR(128),
    traceparent VARCHAR(128),
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'FAILED', 'DEAD_LETTER')),
    worker_id VARCHAR(128),
    claim_token UUID,
    claimed_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    max_attempts INTEGER NOT NULL DEFAULT 0 CHECK (max_attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ,
    kafka_partition INTEGER,
    kafka_offset BIGINT,
    last_error VARCHAR(512),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_consent_outbox_sequence_no UNIQUE (sequence_no),
    CONSTRAINT uq_consent_outbox_event_id UNIQUE (event_id)
);

ALTER TABLE public.consent_outbox_events
    ADD COLUMN IF NOT EXISTS driver_ref VARCHAR(128);

ALTER TABLE public.consent_outbox_events
    ADD COLUMN IF NOT EXISTS worker_id VARCHAR(128);

CREATE INDEX IF NOT EXISTS idx_outbox_relay_poll
    ON public.consent_outbox_events (sequence_no ASC)
    INCLUDE (producer_service, topic, partition_key, status, next_attempt_at, lease_expires_at)
    WHERE status IN ('PENDING', 'IN_FLIGHT', 'FAILED');

CREATE INDEX IF NOT EXISTS idx_outbox_hol_partition
    ON public.consent_outbox_events (topic, partition_key, sequence_no ASC)
    WHERE status IN ('PENDING', 'IN_FLIGHT', 'FAILED');

CREATE INDEX IF NOT EXISTS idx_outbox_tenant_seq
    ON public.consent_outbox_events (tenant_id, sequence_no DESC);

CREATE INDEX IF NOT EXISTS idx_outbox_tenant_producer_driver
    ON public.consent_outbox_events (tenant_id, producer_service, driver_ref);

CREATE TABLE IF NOT EXISTS public.processed_outbox_events (
    consumer_group VARCHAR(128) NOT NULL,
    event_id UUID NOT NULL,
    topic VARCHAR(128) NOT NULL,
    kafka_partition INTEGER NOT NULL,
    kafka_offset BIGINT NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_group, event_id)
);

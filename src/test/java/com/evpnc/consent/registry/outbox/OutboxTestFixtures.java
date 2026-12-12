package com.evpnc.consent.registry.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

final class OutboxTestFixtures {

    private OutboxTestFixtures() { }

    static OutboxEvent grantEvent(String tenantId, UUID grantId, int ver, String driverRef, int maxAtt, Instant now) {
        String st = ver == 1 ? "ACTIVE" : "REVOKED";
        UUID eid = DeterministicEventId.forGrantChanged(tenantId, grantId, ver, st);
        return OutboxEvent.pending("consent-registry", tenantId, "CONSENT_GRANT", grantId, ver, driverRef, eid,
                ver == 1 ? "RoamingGrantActive" : "RoamingGrantRevoked", "ev.consent.grant-changed.v1",
                tenantId + ":" + grantId, "{\"grantId\":\"" + grantId + "\",\"status\":\"" + st + "\"}",
                "{\"ce_id\":\"" + eid + "\"}", "corr-1",
                OutboxSupport.resolveOrGenerateTraceparent(null), maxAtt, now);
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) { this.current = new AtomicReference<>(initial); }

        void advance(Duration delta) { current.updateAndGet(t -> t.plus(delta)); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current.get(); }
    }
}

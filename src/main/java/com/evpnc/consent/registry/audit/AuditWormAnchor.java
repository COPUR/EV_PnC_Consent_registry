package com.evpnc.consent.registry.audit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Immutable daily WORM root-hash anchor anchored per tenant audit chain (RC-AUD-001/002).
 */
public record AuditWormAnchor(
        UUID anchorId,
        String tenantId,
        LocalDate anchorDate,
        String dailyRootHash,
        String wormObjectUri,
        long anchoredRecordCount,
        long firstSequenceNumber,
        long lastSequenceNumber,
        String anchoredBy,
        Instant anchoredAt) {
}

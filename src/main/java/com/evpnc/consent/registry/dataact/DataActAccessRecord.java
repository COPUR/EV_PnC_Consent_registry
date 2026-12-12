package com.evpnc.consent.registry.dataact;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Audit record for each EU Data Act third-party data package access (CON-37 / EV-13). */
public record DataActAccessRecord(
        UUID accessId, UUID shareId, String recipientId, String driverRef, String vehicleId,
        UUID grantId, Set<String> grantedCategories, String traceparent, Instant accessedAt) {
}

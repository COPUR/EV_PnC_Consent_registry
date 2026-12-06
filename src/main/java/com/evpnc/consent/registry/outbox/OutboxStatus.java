package com.evpnc.consent.registry.outbox;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.util.Locale;

/**
 * Lifecycle status of a transactional outbox entry in {@code consent_outbox_events}.
 */
public enum OutboxStatus {
    PENDING, IN_FLIGHT, PUBLISHED, FAILED, DEAD_LETTER;

    public boolean isUnpublished() {
        return this == PENDING || this == IN_FLIGHT || this == FAILED;
    }

    public static OutboxStatus parseFilterStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_OUTBOX_STATUS",
                    "Outbox status filter must not be blank");
        }
        String norm = rawStatus.trim().toUpperCase(Locale.ROOT);
        if ("FAILED_RETRYABLE".equals(norm)) {
            return FAILED;
        }
        try {
            return OutboxStatus.valueOf(norm);
        } catch (IllegalArgumentException ex) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_OUTBOX_STATUS",
                    "Unsupported outbox status: " + rawStatus.trim());
        }
    }
}

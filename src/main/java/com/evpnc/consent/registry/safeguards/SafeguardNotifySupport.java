package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Shared normalization and idempotency-fingerprint helper for safeguard Board notifications.
 */
final class SafeguardNotifySupport {

    private SafeguardNotifySupport() {
    }

    static PreparedNotify prepare(SafeguardRepository.NotifyCommand command) {
        if (command.hubId() == null || command.hubId().isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        String normalizedHub = command.hubId().trim().toLowerCase(Locale.ROOT);
        String normBoardRef = (command.boardNotificationReference() == null
                || command.boardNotificationReference().isBlank())
                ? ""
                : command.boardNotificationReference().trim();
        String normKey = (command.idempotencyKey() == null || command.idempotencyKey().isBlank())
                ? null
                : command.idempotencyKey().trim();
        String requestedTs = command.notifiedAt() == null
                ? "OMITTED"
                : command.notifiedAt().truncatedTo(ChronoUnit.MICROS).toString();
        String fingerprint = command.tenantId().value() + "|" + normalizedHub + "|"
                + requestedTs + "|" + normBoardRef;
        Instant effectiveNotifiedAt = command.notifiedAt() != null
                ? command.notifiedAt()
                : command.updatedAt();
        String boardRefOrNull = normBoardRef.isEmpty() ? null : normBoardRef;
        return new PreparedNotify(normalizedHub, boardRefOrNull, normKey, fingerprint, effectiveNotifiedAt);
    }

    record PreparedNotify(
            String normalizedHub,
            String boardReference,
            String idempotencyKey,
            String fingerprint,
            Instant effectiveNotifiedAt) {
    }
}

package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory {@link SafeguardRepository} test double scoped strictly by {@link TenantId}.
 */
public class InMemorySafeguardRepository implements SafeguardRepository {

    private final ConcurrentMap<TenantHubKey, SafeguardRecord> records = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantIdempotencyKey, IdempotencyEntry> idempotency = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantId, Object> tenantLocks = new ConcurrentHashMap<>();

    @Override
    public SafeguardRecord save(SafeguardRecord record) {
        records.put(new TenantHubKey(record.tenantId(), record.hubId()), record);
        return record;
    }

    @Override
    public Optional<SafeguardRecord> findByTenantAndHub(TenantId tenantId, String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return Optional.empty();
        }
        String normalizedHubId = hubId.trim().toLowerCase(Locale.ROOT);
        return Optional.ofNullable(records.get(new TenantHubKey(tenantId, normalizedHubId)));
    }

    @Override
    public List<SafeguardRecord> findByTenant(TenantId tenantId) {
        return records.values().stream()
                .filter(record -> record.tenantId().equals(tenantId))
                .toList();
    }

    @Override
    public List<SafeguardRecord> findByTenantBounded(TenantId tenantId, int maxRecords) {
        int safeMax = Math.max(1, maxRecords);
        return records.values().stream()
                .filter(record -> record.tenantId().equals(tenantId))
                .sorted(Comparator.comparing(SafeguardRecord::updatedAt).reversed()
                        .thenComparing(SafeguardRecord::hubId))
                .limit(safeMax)
                .toList();
    }

    @Override
    public List<SafeguardRecord> findAlertCandidates(
            TenantId tenantId,
            Instant expiryHorizon,
            int maxRecords) {
        Objects.requireNonNull(expiryHorizon, "expiryHorizon must not be null");
        int safeMax = Math.max(1, maxRecords);
        return records.values().stream()
                .filter(record -> record.tenantId().equals(tenantId))
                .filter(record -> record.status() != SafeguardStatus.REVOKED)
                .filter(record -> record.status() == SafeguardStatus.EXPIRED
                        || (record.expiresAt() != null && !record.expiresAt().isAfter(expiryHorizon))
                        || (record.mechanism() == SafeguardMechanism.KVKK_STANDARD_CONTRACT
                                && record.kvkkNotifiedAt() == null))
                .sorted(Comparator.comparing(
                                SafeguardRecord::expiresAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(SafeguardRecord::signedAt)
                        .thenComparing(SafeguardRecord::hubId))
                .limit(safeMax)
                .toList();
    }

    @Override
    public NotifyResult notifyBoardFiling(NotifyCommand command) {
        Objects.requireNonNull(command, "command must not be null");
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
        String fingerprint = command.tenantId().value() + "|" + normalizedHub + "|"
                + command.notifiedAt().truncatedTo(ChronoUnit.MICROS) + "|" + normBoardRef;

        Object lock = tenantLocks.computeIfAbsent(command.tenantId(), ignored -> new Object());
        synchronized (lock) {
            if (normKey != null) {
                IdempotencyEntry existingIdem = idempotency.get(
                        new TenantIdempotencyKey(command.tenantId(), normKey));
                if (existingIdem != null) {
                    if (!existingIdem.fingerprint().equals(fingerprint)) {
                        throw new DomainException(
                                ErrorKind.CONFLICT,
                                "IDEMPOTENCY_CONFLICT",
                                "Idempotency-Key already used with a different safeguard notification payload");
                    }
                    SafeguardRecord rec = records.get(new TenantHubKey(command.tenantId(), existingIdem.hubId()));
                    if (rec == null) {
                        throw new DomainException(
                                ErrorKind.NOT_FOUND,
                                "SAFEGUARD_NOT_FOUND",
                                "No safeguard record found for hub: " + existingIdem.hubId());
                    }
                    return new NotifyResult(rec, false);
                }
            }

            TenantHubKey key = new TenantHubKey(command.tenantId(), normalizedHub);
            SafeguardRecord existing = records.get(key);
            if (existing == null) {
                throw new DomainException(
                        ErrorKind.NOT_FOUND,
                        "SAFEGUARD_NOT_FOUND",
                        "No safeguard record found for hub: " + command.hubId());
            }
            SafeguardRecord updated = existing.markBoardNotified(
                    command.notifiedAt(),
                    normBoardRef.isEmpty() ? null : normBoardRef,
                    command.updatedAt());
            records.put(key, updated);
            if (normKey != null) {
                idempotency.put(
                        new TenantIdempotencyKey(command.tenantId(), normKey),
                        new IdempotencyEntry(fingerprint, normalizedHub));
            }
            return new NotifyResult(updated, true);
        }
    }

    private record TenantHubKey(TenantId tenantId, String hubId) {
    }

    private record TenantIdempotencyKey(TenantId tenantId, String key) {
    }

    private record IdempotencyEntry(String fingerprint, String hubId) {
    }
}

package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link SafeguardRepository} isolated per tenant schema.
 */
@Repository
public class JdbcSafeguardRepository implements SafeguardRepository {

    private final SpringDataSafeguardRepository repository;
    private final SpringDataSafeguardNotifyIdempotencyRepository idempotencyRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;

    @Autowired
    public JdbcSafeguardRepository(
            SpringDataSafeguardRepository repository,
            SpringDataSafeguardNotifyIdempotencyRepository idempotencyRepository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.idempotencyRepository = Objects.requireNonNull(
                idempotencyRepository, "idempotencyRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public SafeguardRecord save(SafeguardRecord record) {
        Objects.requireNonNull(record, "record must not be null");
        SafeguardEntity entity = toEntity(record);
        schemaExecutor.executeInTenantSchemaVoid(record.tenantId(), () -> {
            if (repository.existsById(entity.hubId())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
        return record;
    }

    @Override
    public Optional<SafeguardRecord> findByTenantAndHub(TenantId tenantId, String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return Optional.empty();
        }
        String normalizedHubId = hubId.trim().toLowerCase(Locale.ROOT);
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findById(normalizedHubId).map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public List<SafeguardRecord> findByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findAll().stream().map(entity -> toDomain(tenantId, entity)).toList());
    }

    @Override
    public List<SafeguardRecord> findByTenantBounded(TenantId tenantId, int maxRecords) {
        int safeMax = Math.max(1, maxRecords);
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findByOrderByUpdatedAtDescHubIdAsc(PageRequest.of(0, safeMax)).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public List<SafeguardRecord> findAlertCandidates(
            TenantId tenantId,
            Instant expiryHorizon,
            int maxRecords) {
        Objects.requireNonNull(expiryHorizon, "expiryHorizon must not be null");
        int safeMax = Math.max(1, maxRecords);
        OffsetDateTime horizonTs = JdbcTimeMapper.toOffsetDateTime(expiryHorizon);
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findAlertCandidates(horizonTs, safeMax).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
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

        return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "safeguard_notify", () -> {
            if (normKey != null) {
                Optional<SafeguardNotifyIdempotencyEntity> idem =
                        idempotencyRepository.findById("NOTIFY:" + normKey);
                if (idem.isPresent()) {
                    if (!idem.get().fingerprint().equals(fingerprint)) {
                        throw new DomainException(
                                ErrorKind.CONFLICT,
                                "IDEMPOTENCY_CONFLICT",
                                "Idempotency-Key already used with a different safeguard notification payload");
                    }
                    SafeguardRecord existing = repository.findById(idem.get().hubId())
                            .map(entity -> toDomain(command.tenantId(), entity))
                            .orElseThrow(() -> new DomainException(
                                    ErrorKind.NOT_FOUND,
                                    "SAFEGUARD_NOT_FOUND",
                                    "No safeguard record found for hub: " + idem.get().hubId()));
                    return new NotifyResult(existing, false);
                }
            }

            SafeguardRecord existing = repository.findById(normalizedHub)
                    .map(entity -> toDomain(command.tenantId(), entity))
                    .orElseThrow(() -> new DomainException(
                            ErrorKind.NOT_FOUND,
                            "SAFEGUARD_NOT_FOUND",
                            "No safeguard record found for hub: " + command.hubId()));

            SafeguardRecord updated = existing.markBoardNotified(
                    command.notifiedAt(),
                    normBoardRef.isEmpty() ? null : normBoardRef,
                    command.updatedAt());
            aggregateTemplate.update(toEntity(updated));

            if (normKey != null) {
                aggregateTemplate.insert(new SafeguardNotifyIdempotencyEntity(
                        "NOTIFY:" + normKey, fingerprint, normalizedHub));
            }
            return new NotifyResult(updated, true);
        });
    }

    private static SafeguardEntity toEntity(SafeguardRecord record) {
        return new SafeguardEntity(
                record.hubId(),
                record.safeguardId(),
                record.jurisdictionCountry(),
                record.mechanism().name(),
                record.contractReference(),
                record.status().name(),
                JdbcTimeMapper.toOffsetDateTime(record.signedAt()),
                JdbcTimeMapper.toOffsetDateTime(record.kvkkNotifiedAt()),
                record.boardNotificationReference(),
                JdbcTimeMapper.toOffsetDateTime(record.effectiveFrom()),
                JdbcTimeMapper.toOffsetDateTime(record.expiresAt()),
                JdbcTimeMapper.toOffsetDateTime(record.updatedAt()),
                record.version());
    }

    private static SafeguardRecord toDomain(TenantId tenantId, SafeguardEntity entity) {
        return new SafeguardRecord(
                entity.safeguardId(),
                tenantId,
                entity.hubId(),
                entity.jurisdictionCountry(),
                SafeguardMechanism.valueOf(entity.mechanism()),
                entity.contractReference(),
                SafeguardStatus.valueOf(entity.status()),
                JdbcTimeMapper.toInstant(entity.signedAt()),
                JdbcTimeMapper.toInstant(entity.kvkkNotifiedAt()),
                entity.boardNotificationReference(),
                JdbcTimeMapper.toInstant(entity.effectiveFrom()),
                JdbcTimeMapper.toInstant(entity.expiresAt()),
                JdbcTimeMapper.toInstant(entity.updatedAt()),
                entity.version());
    }
}

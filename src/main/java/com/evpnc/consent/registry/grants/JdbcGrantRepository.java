package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.persistence.JdbcJsonCodec;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link GrantRepository} persisting consent grants, idempotency entries, and
 * revocation events inside each tenant's PostgreSQL schema.
 */
@Repository
public class JdbcGrantRepository implements GrantRepository {

    private final SpringDataGrantRepository grantRepository;
    private final SpringDataGrantIdempotencyRepository idempotencyRepository;
    private final SpringDataGrantRevocationEventRepository revocationEventRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcJsonCodec jsonCodec;
    private final ConcurrentMap<TenantId, Object> tenantLocks = new ConcurrentHashMap<>();

    public JdbcGrantRepository(
            SpringDataGrantRepository grantRepository,
            SpringDataGrantIdempotencyRepository idempotencyRepository,
            SpringDataGrantRevocationEventRepository revocationEventRepository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor,
            JdbcJsonCodec jsonCodec) {
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository must not be null");
        this.idempotencyRepository = Objects.requireNonNull(
                idempotencyRepository,
                "idempotencyRepository must not be null");
        this.revocationEventRepository = Objects.requireNonNull(
                revocationEventRepository,
                "revocationEventRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec must not be null");
    }

    @Override
    public ConsentGrant save(ConsentGrant grant) {
        Objects.requireNonNull(grant, "grant must not be null");
        Object lock = tenantLocks.computeIfAbsent(grant.tenantId(), ignored -> new Object());
        synchronized (lock) {
            schemaExecutor.executeInTenantSchemaVoid(grant.tenantId(), () -> {
                Optional<ConsentGrantEntity> existing = grantRepository.findById(grant.grantId());
                long sequence = existing.map(ConsentGrantEntity::createdSequence)
                        .orElseGet(() -> grantRepository.findTopByOrderByCreatedSequenceDesc()
                                .map(top -> top.createdSequence() + 1L)
                                .orElse(1L));
                ConsentGrantEntity entity = new ConsentGrantEntity(
                        grant.grantId(),
                        grant.version(),
                        grant.driverRef(),
                        grant.hubId(),
                        grant.purposeCode(),
                        jsonCodec.writeStringSet(grant.dataCategories()),
                        grant.status().name(),
                        grant.legalBasis(),
                        grant.noticeVersion(),
                        grant.noticeContentHash(),
                        grant.safeguardId(),
                        grant.safeguardMechanism().name(),
                        grant.source().name(),
                        grant.collectionMethod().name(),
                        grant.language(),
                        grant.latestReceiptId(),
                        JdbcTimeMapper.toOffsetDateTime(grant.grantedAt()),
                        JdbcTimeMapper.toOffsetDateTime(grant.expiresAt()),
                        JdbcTimeMapper.toOffsetDateTime(grant.revokedAt()),
                        grant.revocationReason() == null ? null : grant.revocationReason().name(),
                        grant.revocationDetail(),
                        grant.revokedBy(),
                        JdbcTimeMapper.toOffsetDateTime(grant.updatedAt()),
                        sequence);
                if (existing.isPresent()) {
                    aggregateTemplate.update(entity);
                } else {
                    aggregateTemplate.insert(entity);
                }
            });
        }
        return grant;
    }

    @Override
    public Optional<ConsentGrant> findByTenantAndId(TenantId tenantId, UUID grantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> grantRepository.findById(grantId).map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public List<ConsentGrant> findByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> grantRepository.findAllByOrderByCreatedSequenceDesc().stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public List<ConsentGrant> findByTenantDriverAndHub(TenantId tenantId, String driverRef, String hubId) {
        String normalizedDriver = driverRef.trim();
        String normalizedHub = hubId.trim().toLowerCase(Locale.ROOT);
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> grantRepository.findByDriverRefAndHubIdOrderByCreatedSequenceDesc(
                                normalizedDriver,
                                normalizedHub).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public List<ConsentGrant> findByTenantDriverHubPurpose(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode) {
        String normalizedDriver = driverRef.trim();
        String normalizedHub = hubId.trim().toLowerCase(Locale.ROOT);
        String normalizedPurpose = purposeCode.trim().toUpperCase(Locale.ROOT);
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> grantRepository.findByDriverRefAndHubIdAndPurposeCodeOrderByCreatedSequenceDesc(
                                normalizedDriver,
                                normalizedHub,
                                normalizedPurpose).stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> idempotencyRepository.findById(scopedKey)
                        .map(entity -> new IdempotencyEntry(entity.fingerprint(), entity.grantId())));
    }

    @Override
    public void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepository.existsById(scopedKey)) {
                aggregateTemplate.insert(new GrantIdempotencyEntity(
                        scopedKey,
                        entry.fingerprint(),
                        entry.grantId()));
            }
        });
    }

    @Override
    public GrantRevokedEvent saveRevocationEvent(GrantRevokedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        Object lock = tenantLocks.computeIfAbsent(event.tenantId(), ignored -> new Object());
        synchronized (lock) {
            schemaExecutor.executeInTenantSchemaVoid(event.tenantId(), () -> {
                long sequence = revocationEventRepository.findTopByOrderByCreatedSequenceDesc()
                        .map(top -> top.createdSequence() + 1L)
                        .orElse(1L);
                GrantRevocationEventEntity entity = new GrantRevocationEventEntity(
                        event.eventId(),
                        event.grantId(),
                        event.version(),
                        event.driverRef(),
                        event.hubId(),
                        event.purposeCode(),
                        event.reasonCode().name(),
                        event.initiatedBy(),
                        event.receiptId(),
                        JdbcTimeMapper.toOffsetDateTime(event.revokedAt()),
                        JdbcTimeMapper.toOffsetDateTime(event.propagationDeadlineAt()),
                        event.correlationId(),
                        sequence);
                aggregateTemplate.insert(entity);
            });
        }
        return event;
    }

    @Override
    public List<GrantRevokedEvent> findRevocationEventsByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> revocationEventRepository.findAllByOrderByCreatedSequenceAsc().stream()
                        .map(entity -> toRevocationEvent(tenantId, entity))
                        .toList());
    }

    private ConsentGrant toDomain(TenantId tenantId, ConsentGrantEntity entity) {
        return new ConsentGrant(
                entity.grantId(),
                tenantId,
                entity.version(),
                entity.driverRef(),
                entity.hubId(),
                entity.purposeCode(),
                jsonCodec.readStringSet(entity.dataCategoriesJson()),
                GrantStatus.valueOf(entity.status()),
                entity.legalBasis(),
                entity.noticeVersion(),
                entity.noticeContentHash(),
                entity.safeguardId(),
                SafeguardMechanism.valueOf(entity.safeguardMechanism()),
                ConsentSource.valueOf(entity.source()),
                CollectionMethod.valueOf(entity.collectionMethod()),
                entity.language(),
                entity.latestReceiptId(),
                JdbcTimeMapper.toInstant(entity.grantedAt()),
                JdbcTimeMapper.toInstant(entity.expiresAt()),
                JdbcTimeMapper.toInstant(entity.revokedAt()),
                entity.revocationReason() == null ? null : RevocationReasonCode.valueOf(entity.revocationReason()),
                entity.revocationDetail(),
                entity.revokedBy(),
                JdbcTimeMapper.toInstant(entity.updatedAt()));
    }

    private static GrantRevokedEvent toRevocationEvent(TenantId tenantId, GrantRevocationEventEntity entity) {
        return new GrantRevokedEvent(
                entity.eventId(),
                entity.grantId(),
                tenantId,
                entity.version(),
                entity.driverRef(),
                entity.hubId(),
                entity.purposeCode(),
                RevocationReasonCode.valueOf(entity.reasonCode()),
                entity.initiatedBy(),
                entity.receiptId(),
                JdbcTimeMapper.toInstant(entity.revokedAt()),
                JdbcTimeMapper.toInstant(entity.propagationDeadlineAt()),
                entity.correlationId());
    }
}

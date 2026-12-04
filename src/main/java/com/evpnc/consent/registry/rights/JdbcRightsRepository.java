package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.persistence.JdbcJsonCodec;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link RightsRepository} isolated per tenant schema.
 */
@Repository
public class JdbcRightsRepository implements RightsRepository {

    private final SpringDataRightsRepository rightsRepository;
    private final SpringDataRightsIdempotencyRepository idempotencyRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcJsonCodec jsonCodec;
    private final ConcurrentMap<TenantId, Object> tenantLocks = new ConcurrentHashMap<>();

    public JdbcRightsRepository(
            SpringDataRightsRepository rightsRepository,
            SpringDataRightsIdempotencyRepository idempotencyRepository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor,
            JdbcJsonCodec jsonCodec) {
        this.rightsRepository = Objects.requireNonNull(rightsRepository, "rightsRepository must not be null");
        this.idempotencyRepository = Objects.requireNonNull(
                idempotencyRepository,
                "idempotencyRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec must not be null");
    }

    @Override
    public RightsRequest save(RightsRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        Object lock = tenantLocks.computeIfAbsent(request.tenantId(), ignored -> new Object());
        synchronized (lock) {
            schemaExecutor.executeInTenantSchemaVoid(request.tenantId(), () -> {
                Optional<RightsRequestEntity> existing = rightsRepository.findById(request.requestId());
                long sequence = existing.map(RightsRequestEntity::createdSequence)
                        .orElseGet(() -> rightsRepository.findTopByOrderByCreatedSequenceDesc()
                                .map(top -> top.createdSequence() + 1L)
                                .orElse(1L));
                RightsRequestEntity entity = new RightsRequestEntity(
                        request.requestId(),
                        request.version(),
                        request.driverRef(),
                        request.rightType().name(),
                        request.status().name(),
                        jsonCodec.writeUuidCollection(request.targetGrantIds()),
                        jsonCodec.writeUuidCollection(request.revokedGrantIds()),
                        request.reason(),
                        request.preferredLanguage(),
                        request.channel().name(),
                        request.handledBy(),
                        request.resolutionSummary(),
                        JdbcTimeMapper.toOffsetDateTime(request.submittedAt()),
                        JdbcTimeMapper.toOffsetDateTime(request.targetDueAt()),
                        JdbcTimeMapper.toOffsetDateTime(request.legalDueAt()),
                        JdbcTimeMapper.toOffsetDateTime(request.resolvedAt()),
                        JdbcTimeMapper.toOffsetDateTime(request.updatedAt()),
                        sequence);
                if (existing.isPresent()) {
                    aggregateTemplate.update(entity);
                } else {
                    aggregateTemplate.insert(entity);
                }
            });
        }
        return request;
    }

    @Override
    public Optional<RightsRequest> findByTenantAndId(TenantId tenantId, UUID requestId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> rightsRepository.findById(requestId).map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public List<RightsRequest> findByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> rightsRepository.findAllByOrderByCreatedSequenceDesc().stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
    }

    @Override
    public Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> idempotencyRepository.findById(scopedKey)
                        .map(entity -> new IdempotencyEntry(entity.fingerprint(), entity.requestId())));
    }

    @Override
    public void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepository.existsById(scopedKey)) {
                aggregateTemplate.insert(new RightsIdempotencyEntity(
                        scopedKey,
                        entry.fingerprint(),
                        entry.requestId()));
            }
        });
    }

    private RightsRequest toDomain(TenantId tenantId, RightsRequestEntity entity) {
        return new RightsRequest(
                entity.requestId(),
                tenantId,
                entity.version(),
                entity.driverRef(),
                RightType.valueOf(entity.rightType()),
                RightsRequestStatus.valueOf(entity.status()),
                jsonCodec.readUuidSet(entity.targetGrantIdsJson()),
                jsonCodec.readUuidList(entity.revokedGrantIdsJson()),
                entity.reason(),
                entity.preferredLanguage(),
                ConsentSource.valueOf(entity.channel()),
                entity.handledBy(),
                entity.resolutionSummary(),
                JdbcTimeMapper.toInstant(entity.submittedAt()),
                JdbcTimeMapper.toInstant(entity.targetDueAt()),
                JdbcTimeMapper.toInstant(entity.legalDueAt()),
                JdbcTimeMapper.toInstant(entity.resolvedAt()),
                JdbcTimeMapper.toInstant(entity.updatedAt()));
    }
}

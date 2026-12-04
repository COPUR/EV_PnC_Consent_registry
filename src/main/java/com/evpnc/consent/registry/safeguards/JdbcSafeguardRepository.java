package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link SafeguardRepository} isolated per tenant schema.
 */
@Repository
public class JdbcSafeguardRepository implements SafeguardRepository {

    private final SpringDataSafeguardRepository repository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;

    public JdbcSafeguardRepository(
            SpringDataSafeguardRepository repository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public SafeguardRecord save(SafeguardRecord record) {
        Objects.requireNonNull(record, "record must not be null");
        SafeguardEntity entity = new SafeguardEntity(
                record.hubId(),
                record.safeguardId(),
                record.jurisdictionCountry(),
                record.mechanism().name(),
                record.contractReference(),
                record.status().name(),
                JdbcTimeMapper.toOffsetDateTime(record.signedAt()),
                JdbcTimeMapper.toOffsetDateTime(record.kvkkNotifiedAt()),
                JdbcTimeMapper.toOffsetDateTime(record.effectiveFrom()),
                JdbcTimeMapper.toOffsetDateTime(record.expiresAt()),
                JdbcTimeMapper.toOffsetDateTime(record.updatedAt()));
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
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findById(normalizedHubId).map(entity -> toDomain(tenantId, entity)));
    }

    @Override
    public List<SafeguardRecord> findByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> repository.findAll().stream()
                        .map(entity -> toDomain(tenantId, entity))
                        .toList());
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
                JdbcTimeMapper.toInstant(entity.effectiveFrom()),
                JdbcTimeMapper.toInstant(entity.expiresAt()),
                JdbcTimeMapper.toInstant(entity.updatedAt()));
    }
}

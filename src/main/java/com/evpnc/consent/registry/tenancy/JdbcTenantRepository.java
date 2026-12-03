package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.persistence.TenantSchemaManager;
import com.evpnc.consent.registry.persistence.TenantSchemaNaming;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link TenantRepository} persisting tenant metadata in {@code registry_global}
 * and provisioning each tenant's dedicated Flyway-managed schema.
 */
@Repository
public class JdbcTenantRepository implements TenantRepository {

    private final SpringDataTenantRepository repository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaManager schemaManager;
    private final TenantSchemaExecutor schemaExecutor;

    public JdbcTenantRepository(
            SpringDataTenantRepository repository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaManager schemaManager,
            TenantSchemaExecutor schemaExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaManager = Objects.requireNonNull(schemaManager, "schemaManager must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
    }

    @Override
    public TenantRecord save(TenantRecord tenantRecord) {
        Objects.requireNonNull(tenantRecord, "tenantRecord must not be null");
        String schemaName = schemaManager.ensureTenantSchema(tenantRecord.tenantId());
        TenantEntity entity = new TenantEntity(
                tenantRecord.tenantId().value(),
                schemaName,
                tenantRecord.displayName(),
                tenantRecord.status().name(),
                JdbcTimeMapper.toOffsetDateTime(tenantRecord.createdAt()));
        schemaExecutor.executeInGlobalSchema(() -> {
            if (repository.existsById(entity.tenantId())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return null;
        });
        return tenantRecord;
    }

    @Override
    public Optional<TenantRecord> findById(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return schemaExecutor.executeInGlobalSchema(() -> repository.findById(tenantId.value())
                .map(JdbcTenantRepository::toDomain));
    }

    @Override
    public List<TenantRecord> findAll() {
        return schemaExecutor.executeInGlobalSchema(() -> repository.findAll().stream()
                .map(JdbcTenantRepository::toDomain)
                .toList());
    }

    public Optional<String> findSchemaName(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return schemaExecutor.executeInGlobalSchema(() -> repository.findById(tenantId.value())
                .map(TenantEntity::schemaName));
    }

    private static TenantRecord toDomain(TenantEntity entity) {
        TenantSchemaNaming.validateSchemaName(entity.schemaName());
        return new TenantRecord(
                TenantId.of(entity.tenantId()),
                entity.displayName(),
                TenantStatus.valueOf(entity.status()),
                JdbcTimeMapper.toInstant(entity.createdAt()));
    }
}

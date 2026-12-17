package com.evpnc.consent.registry.dataact;

import com.evpnc.consent.registry.persistence.JdbcJsonCodec;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Tenant-isolated JDBC repository for EU Data Act shares, idempotency, and access logs (CON-37).
 */
@Repository
public class JdbcDataActShareRepository {

    private final SpringDataDataActShareRepository shareRepo;
    private final SpringDataDataActIdempotencyRepository idempotencyRepo;
    private final SpringDataDataActAccessRepository accessRepo;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcJsonCodec jsonCodec;

    public JdbcDataActShareRepository(
            SpringDataDataActShareRepository shareRepo,
            SpringDataDataActIdempotencyRepository idempotencyRepo,
            SpringDataDataActAccessRepository accessRepo,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor,
            JdbcJsonCodec jsonCodec) {
        this.shareRepo = shareRepo;
        this.idempotencyRepo = idempotencyRepo;
        this.accessRepo = accessRepo;
        this.aggregateTemplate = aggregateTemplate;
        this.schemaExecutor = schemaExecutor;
        this.jsonCodec = jsonCodec;
    }

    public <T> T inDataActLock(TenantId tenantId, Supplier<T> action) {
        return schemaExecutor.executeInTenantSchemaLocked(tenantId, "data_act", action);
    }

    public DataActShare saveShare(DataActShare share) {
        return schemaExecutor.executeInTenantSchema(share.tenantId(), () -> {
            Optional<DataActShareEntity> existing = shareRepo.findById(share.shareId());
            long seq = existing.map(DataActShareEntity::createdSequence)
                    .orElseGet(() -> schemaExecutor.nextSequenceValue("seq_data_act_shares_created"));
            DataActShareEntity entity = new DataActShareEntity(share.shareId(), share.driverRef(),
                    share.vehicleId(), share.recipientId(), share.recipientName(), share.hubId(),
                    share.purposeCode(), share.grantId(), share.mandateId(),
                    jsonCodec.writeStringSet(share.dataCategories()), share.status().name(),
                    share.humanConfirmed(), share.confirmedBy(),
                    JdbcTimeMapper.toOffsetDateTime(share.confirmedAt()),
                    JdbcTimeMapper.toOffsetDateTime(share.revokedAt()), share.revocationReason(),
                    JdbcTimeMapper.toOffsetDateTime(share.expiresAt()),
                    JdbcTimeMapper.toOffsetDateTime(share.createdAt()),
                    JdbcTimeMapper.toOffsetDateTime(share.updatedAt()), seq);
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return share;
        });
    }

    public Optional<DataActShare> findShare(TenantId tenantId, UUID shareId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> shareRepo.findById(shareId).map(e -> toDomain(tenantId, e)));
    }

    public List<DataActShare> findShares(TenantId tenantId, String driverRef) {
        return findShares(tenantId, driverRef, PageRequest.of(0, 200));
    }

    public List<DataActShare> findShares(TenantId tenantId, String driverRef, Pageable pageable) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<DataActShareEntity> rows = (driverRef == null || driverRef.isBlank())
                    ? shareRepo.findAllByOrderByCreatedSequenceDesc(pageable)
                    : shareRepo.findByDriverRefOrderByCreatedSequenceDesc(driverRef.trim(), pageable);
            return rows.stream().map(e -> toDomain(tenantId, e)).toList();
        });
    }

    public Optional<DataActIdempotencyEntity> findIdempotency(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> idempotencyRepo.findById(scopedKey));
    }

    public void saveIdempotency(
            TenantId tenantId, String scopedKey, String fingerprint, UUID shareId, String responseJson) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepo.existsById(scopedKey)) {
                aggregateTemplate.insert(
                        new DataActIdempotencyEntity(scopedKey, fingerprint, shareId, responseJson));
            }
        });
    }

    public void saveAccessLog(TenantId tenantId, DataActAccessRecord record) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            long seq = schemaExecutor.nextSequenceValue("seq_data_act_access_created");
            aggregateTemplate.insert(new DataActAccessEntity(record.accessId(), record.shareId(),
                    record.recipientId(), record.driverRef(), record.vehicleId(), record.grantId(),
                    jsonCodec.writeStringSet(record.grantedCategories()), record.traceparent(),
                    JdbcTimeMapper.toOffsetDateTime(record.accessedAt()), seq));
        });
    }

    public List<DataActAccessRecord> findAccessLogsByTenant(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> accessRepo.findAllByOrderByCreatedSequenceDesc().stream()
                        .map(e -> new DataActAccessRecord(e.accessId(), e.shareId(), e.recipientId(),
                                e.driverRef(), e.vehicleId(), e.grantId(),
                                jsonCodec.readStringSet(e.grantedCategoriesJson()), e.traceparent(),
                                JdbcTimeMapper.toInstant(e.accessedAt())))
                        .toList());
    }

    private DataActShare toDomain(TenantId tenantId, DataActShareEntity e) {
        return new DataActShare(e.shareId(), tenantId, e.driverRef(), e.vehicleId(), e.recipientId(),
                e.recipientName(), e.hubId(), e.purposeCode(), e.grantId(), e.mandateId(),
                jsonCodec.readStringSet(e.dataCategoriesJson()), DataActShareStatus.valueOf(e.status()),
                e.humanConfirmed(), e.confirmedBy(), JdbcTimeMapper.toInstant(e.confirmedAt()),
                JdbcTimeMapper.toInstant(e.revokedAt()), e.revocationReason(),
                JdbcTimeMapper.toInstant(e.expiresAt()), JdbcTimeMapper.toInstant(e.createdAt()),
                JdbcTimeMapper.toInstant(e.updatedAt()));
    }
}

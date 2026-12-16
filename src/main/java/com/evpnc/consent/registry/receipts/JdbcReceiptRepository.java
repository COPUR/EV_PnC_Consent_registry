package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/**
 * Spring Data JDBC {@link ReceiptRepository} storing signed consent receipts losslessly per tenant.
 */
@Repository
public class JdbcReceiptRepository implements ReceiptRepository {

    private final SpringDataReceiptRepository repository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final ObjectMapper objectMapper;

    public JdbcReceiptRepository(SpringDataReceiptRepository repository, JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor, ObjectMapper objectMapper) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public ConsentReceipt save(ConsentReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt must not be null");
        TenantId tenantId = TenantId.of(receipt.tenantId());
        ConsentReceiptEntity entity = new ConsentReceiptEntity(receipt.receiptId(), receipt.grantId(),
                receipt.version(), receipt.status().name(), JdbcTimeMapper.toOffsetDateTime(receipt.issuedAt()),
                objectMapper.writeValueAsString(receipt));
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (repository.existsById(entity.receiptId())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
        return receipt;
    }

    @Override
    public Optional<ConsentReceipt> findLatestByTenantAndGrant(TenantId tenantId, UUID grantId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findTopByGrantIdOrderByVersionDesc(grantId).map(this::toDomain));
    }

    @Override
    public List<ConsentReceipt> findAllByTenantAndGrant(TenantId tenantId, UUID grantId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findByGrantIdOrderByVersionAsc(grantId).stream().map(this::toDomain).toList());
    }

    @Override
    public PagedReceipts findByTenantAndGrantBounded(TenantId tenantId, UUID grantId, int maxResults) {
        int safeMax = Math.max(1, maxResults);
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            Slice<ConsentReceiptEntity> slice = repository.findByGrantIdOrderByVersionAsc(
                    grantId, PageRequest.of(0, safeMax));
            List<ConsentReceipt> items = slice.getContent().stream().map(this::toDomain).toList();
            return new PagedReceipts(items, slice.hasNext());
        });
    }

    @Override
    public List<ConsentReceipt> findByTenantAndIds(TenantId tenantId, Collection<UUID> receiptIds) {
        if (receiptIds == null || receiptIds.isEmpty()) {
            return List.of();
        }
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> repository.findAllById(receiptIds).stream().map(this::toDomain).toList());
    }

    private ConsentReceipt toDomain(ConsentReceiptEntity entity) {
        return objectMapper.readValue(entity.receiptJson(), ConsentReceipt.class);
    }
}

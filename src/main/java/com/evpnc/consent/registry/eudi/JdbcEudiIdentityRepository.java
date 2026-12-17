package com.evpnc.consent.registry.eudi;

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
 * Tenant-isolated JDBC repository for EUDI trusted PID issuers, identity bindings, and
 * idempotency records (CON-38 / EV-14).
 */
@Repository
public class JdbcEudiIdentityRepository {

    private final SpringDataTrustedPidIssuerRepository issuerRepo;
    private final SpringDataEudiPidBindingRepository bindingRepo;
    private final SpringDataEudiIdempotencyRepository idempotencyRepo;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;

    public JdbcEudiIdentityRepository(
            SpringDataTrustedPidIssuerRepository issuerRepo,
            SpringDataEudiPidBindingRepository bindingRepo,
            SpringDataEudiIdempotencyRepository idempotencyRepo,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor) {
        this.issuerRepo = issuerRepo;
        this.bindingRepo = bindingRepo;
        this.idempotencyRepo = idempotencyRepo;
        this.aggregateTemplate = aggregateTemplate;
        this.schemaExecutor = schemaExecutor;
    }

    public <T> T inEudiLock(TenantId tenantId, Supplier<T> action) {
        return schemaExecutor.executeInTenantSchemaLocked(tenantId, "eudi", action);
    }

    public TrustedPidIssuer saveIssuer(TrustedPidIssuer issuer) {
        return schemaExecutor.executeInTenantSchema(issuer.tenantId(), () -> {
            TrustedPidIssuerEntity entity = new TrustedPidIssuerEntity(issuer.issuerId(), issuer.displayName(),
                    issuer.publicJwkJson(), issuer.jwkThumbprint(), issuer.assuranceLevel(), issuer.active(),
                    JdbcTimeMapper.toOffsetDateTime(issuer.updatedAt()));
            if (issuerRepo.existsById(issuer.issuerId())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return issuer;
        });
    }

    public Optional<TrustedPidIssuer> findIssuer(TenantId tenantId, String issuerId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> issuerRepo.findById(issuerId).map(e -> toIssuer(tenantId, e)));
    }

    public List<TrustedPidIssuer> findIssuers(TenantId tenantId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> issuerRepo.findAll().stream().map(e -> toIssuer(tenantId, e)).toList());
    }

    public EudiPidBinding saveBinding(EudiPidBinding binding) {
        return schemaExecutor.executeInTenantSchema(binding.tenantId(), () -> {
            Optional<EudiPidBindingEntity> existing = bindingRepo.findById(binding.bindingId());
            long seq = existing.map(EudiPidBindingEntity::createdSequence)
                    .orElseGet(() -> schemaExecutor.nextSequenceValue("seq_eudi_pid_bindings_created"));
            EudiPidBindingEntity entity = new EudiPidBindingEntity(binding.bindingId(), binding.driverRef(),
                    binding.emaid(), binding.pidIssuerId(), binding.pidCredentialHash(),
                    binding.holderJwkThumbprint(), binding.assuranceLevel(), binding.legalBasis().name(),
                    binding.status().name(), binding.rejectionReasonCode(), binding.mandateId(),
                    JdbcTimeMapper.toOffsetDateTime(binding.revokedAt()), binding.revocationReason(),
                    JdbcTimeMapper.toOffsetDateTime(binding.createdAt()),
                    JdbcTimeMapper.toOffsetDateTime(binding.updatedAt()), seq);
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
            return binding;
        });
    }

    public Optional<EudiPidBinding> findBinding(TenantId tenantId, UUID bindingId) {
        return schemaExecutor.executeInTenantSchema(tenantId,
                () -> bindingRepo.findById(bindingId).map(e -> toBinding(tenantId, e)));
    }

    public List<EudiPidBinding> findBindings(TenantId tenantId, String driverRef) {
        return findBindings(tenantId, driverRef, PageRequest.of(0, 200));
    }

    public List<EudiPidBinding> findBindings(TenantId tenantId, String driverRef, Pageable pageable) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            List<EudiPidBindingEntity> rows = (driverRef == null || driverRef.isBlank())
                    ? bindingRepo.findAllByOrderByCreatedSequenceDesc(pageable)
                    : bindingRepo.findByDriverRefOrderByCreatedSequenceDesc(driverRef.trim(), pageable);
            return rows.stream().map(e -> toBinding(tenantId, e)).toList();
        });
    }

    public Optional<EudiIdempotencyEntity> findIdempotency(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> idempotencyRepo.findById(scopedKey));
    }

    public void saveIdempotency(TenantId tenantId, EudiIdempotencyEntity entry) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepo.existsById(entry.scopedKey())) {
                aggregateTemplate.insert(entry);
            }
        });
    }

    private TrustedPidIssuer toIssuer(TenantId tenantId, TrustedPidIssuerEntity e) {
        return new TrustedPidIssuer(tenantId, e.issuerId(), e.displayName(), e.publicJwkJson(),
                e.jwkThumbprint(), e.assuranceLevel(), e.active(), JdbcTimeMapper.toInstant(e.updatedAt()));
    }

    private EudiPidBinding toBinding(TenantId tenantId, EudiPidBindingEntity e) {
        return new EudiPidBinding(e.bindingId(), tenantId, e.driverRef(), e.emaid(), e.pidIssuerId(),
                e.pidCredentialHash(), e.holderJwkThumbprint(), e.assuranceLevel(),
                EudiLegalBasis.valueOf(e.legalBasis()), EudiPidBindingStatus.valueOf(e.status()),
                e.rejectionReasonCode(), e.mandateId(), JdbcTimeMapper.toInstant(e.revokedAt()),
                e.revocationReason(), JdbcTimeMapper.toInstant(e.createdAt()),
                JdbcTimeMapper.toInstant(e.updatedAt()));
    }
}

package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.persistence.JdbcJsonCodec;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link CatalogueRepository} storing tenant-specific roaming hubs and purposes
 * inside each tenant's PostgreSQL schema while falling back to canonical v1 defaults.
 */
@Repository
public class JdbcCatalogueRepository implements CatalogueRepository {

    private final SpringDataRoamingHubRepository hubRepository;
    private final SpringDataConsentPurposeRepository purposeRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final JdbcJsonCodec jsonCodec;
    private final Map<String, RoamingHub> canonicalHubs;
    private final Map<String, ConsentPurpose> canonicalPurposes;

    public JdbcCatalogueRepository(
            SpringDataRoamingHubRepository hubRepository,
            SpringDataConsentPurposeRepository purposeRepository,
            JdbcAggregateTemplate aggregateTemplate,
            TenantSchemaExecutor schemaExecutor,
            JdbcJsonCodec jsonCodec) {
        this.hubRepository = Objects.requireNonNull(hubRepository, "hubRepository must not be null");
        this.purposeRepository = Objects.requireNonNull(purposeRepository, "purposeRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec must not be null");
        this.canonicalHubs = CanonicalCatalogueDefaults.canonicalHubs();
        this.canonicalPurposes = CanonicalCatalogueDefaults.canonicalPurposes();
    }

    @Override
    public RoamingHub saveHub(RoamingHub hub) {
        Objects.requireNonNull(hub, "hub must not be null");
        RoamingHubEntity entity = new RoamingHubEntity(
                hub.hubId(),
                hub.displayName(),
                hub.jurisdictionCountry(),
                hub.active(),
                JdbcTimeMapper.toOffsetDateTime(hub.updatedAt()));
        schemaExecutor.executeInTenantSchemaVoid(hub.tenantId(), () -> {
            if (hubRepository.existsById(entity.hubId())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
        return hub;
    }

    @Override
    public Optional<RoamingHub> findHub(TenantId tenantId, String hubId) {
        String normalized = normalizeHubId(hubId);
        Optional<RoamingHub> tenantEntry = schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> hubRepository.findById(normalized).map(entity -> toHub(tenantId, entity)));
        if (tenantEntry.isPresent()) {
            return tenantEntry;
        }
        RoamingHub canonical = canonicalHubs.get(normalized);
        if (canonical == null) {
            return Optional.empty();
        }
        return Optional.of(new RoamingHub(
                tenantId,
                canonical.hubId(),
                canonical.displayName(),
                canonical.jurisdictionCountry(),
                canonical.active(),
                canonical.updatedAt()));
    }

    @Override
    public List<RoamingHub> findHubsByTenant(TenantId tenantId) {
        Map<String, RoamingHub> merged = new LinkedHashMap<>();
        canonicalHubs.forEach((key, hub) -> merged.put(key, new RoamingHub(
                tenantId,
                hub.hubId(),
                hub.displayName(),
                hub.jurisdictionCountry(),
                hub.active(),
                hub.updatedAt())));
        List<RoamingHubEntity> tenantEntries = schemaExecutor.executeInTenantSchema(
                tenantId,
                hubRepository::findAll);
        for (RoamingHubEntity entity : tenantEntries) {
            RoamingHub hub = toHub(tenantId, entity);
            merged.put(hub.hubId(), hub);
        }
        return List.copyOf(merged.values());
    }

    @Override
    public ConsentPurpose savePurpose(ConsentPurpose purpose) {
        Objects.requireNonNull(purpose, "purpose must not be null");
        ConsentPurposeEntity entity = new ConsentPurposeEntity(
                purpose.purposeCode(),
                purpose.title(),
                purpose.description(),
                jsonCodec.writeStringSet(purpose.dataCategories()),
                purpose.defaultLegalBasis(),
                purpose.noticeVersion(),
                purpose.noticeContentHash(),
                purpose.active(),
                JdbcTimeMapper.toOffsetDateTime(purpose.updatedAt()));
        schemaExecutor.executeInTenantSchemaVoid(purpose.tenantId(), () -> {
            if (purposeRepository.existsById(entity.purposeCode())) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
        return purpose;
    }

    @Override
    public Optional<ConsentPurpose> findPurpose(TenantId tenantId, String purposeCode) {
        String normalized = normalizePurposeCode(purposeCode);
        Optional<ConsentPurpose> tenantEntry = schemaExecutor.executeInTenantSchema(
                tenantId,
                () -> purposeRepository.findById(normalized).map(entity -> toPurpose(tenantId, entity)));
        if (tenantEntry.isPresent()) {
            return tenantEntry;
        }
        ConsentPurpose canonical = canonicalPurposes.get(normalized);
        if (canonical == null) {
            return Optional.empty();
        }
        return Optional.of(new ConsentPurpose(
                tenantId,
                canonical.purposeCode(),
                canonical.title(),
                canonical.description(),
                canonical.dataCategories(),
                canonical.defaultLegalBasis(),
                canonical.noticeVersion(),
                canonical.noticeContentHash(),
                canonical.active(),
                canonical.updatedAt()));
    }

    @Override
    public List<ConsentPurpose> findPurposesByTenant(TenantId tenantId) {
        Map<String, ConsentPurpose> merged = new LinkedHashMap<>();
        canonicalPurposes.forEach((key, purpose) -> merged.put(key, new ConsentPurpose(
                tenantId,
                purpose.purposeCode(),
                purpose.title(),
                purpose.description(),
                purpose.dataCategories(),
                purpose.defaultLegalBasis(),
                purpose.noticeVersion(),
                purpose.noticeContentHash(),
                purpose.active(),
                purpose.updatedAt())));
        List<ConsentPurposeEntity> tenantEntries = schemaExecutor.executeInTenantSchema(
                tenantId,
                purposeRepository::findAll);
        for (ConsentPurposeEntity entity : tenantEntries) {
            ConsentPurpose purpose = toPurpose(tenantId, entity);
            merged.put(purpose.purposeCode(), purpose);
        }
        return List.copyOf(merged.values());
    }

    private RoamingHub toHub(TenantId tenantId, RoamingHubEntity entity) {
        return new RoamingHub(
                tenantId,
                entity.hubId(),
                entity.displayName(),
                entity.jurisdictionCountry(),
                entity.active(),
                JdbcTimeMapper.toInstant(entity.updatedAt()));
    }

    private ConsentPurpose toPurpose(TenantId tenantId, ConsentPurposeEntity entity) {
        return new ConsentPurpose(
                tenantId,
                entity.purposeCode(),
                entity.title(),
                entity.description(),
                jsonCodec.readStringSet(entity.dataCategoriesJson()),
                entity.defaultLegalBasis(),
                entity.noticeVersion(),
                entity.noticeContentHash(),
                entity.active(),
                JdbcTimeMapper.toInstant(entity.updatedAt()));
    }

    private static String normalizeHubId(String hubId) {
        return hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizePurposeCode(String purposeCode) {
        return purposeCode == null ? "" : purposeCode.trim().toUpperCase(Locale.ROOT);
    }
}

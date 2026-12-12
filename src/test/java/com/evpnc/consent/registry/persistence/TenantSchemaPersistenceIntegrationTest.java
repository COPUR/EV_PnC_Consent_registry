package com.evpnc.consent.registry.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.catalogue.CatalogueRepository;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.catalogue.JdbcCatalogueRepository;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.decision.DecisionAuditRepository;
import com.evpnc.consent.registry.decision.JdbcDecisionAuditRepository;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.JdbcGrantRepository;
import com.evpnc.consent.registry.notices.JdbcNoticeRepository;
import com.evpnc.consent.registry.notices.NoticeRepository;
import com.evpnc.consent.registry.propagation.JdbcPropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationStatus;
import com.evpnc.consent.registry.propagation.PropagationTask;
import com.evpnc.consent.registry.receipts.ConsentReceipt;
import com.evpnc.consent.registry.receipts.JdbcReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptStatus;
import com.evpnc.consent.registry.rights.JdbcRightsRepository;
import com.evpnc.consent.registry.rights.RightsRepository;
import com.evpnc.consent.registry.safeguards.JdbcSafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardRecord;
import com.evpnc.consent.registry.safeguards.SafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.tenancy.JdbcTenantRepository;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantRecord;
import com.evpnc.consent.registry.tenancy.TenantRepository;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import com.evpnc.consent.registry.tenancy.TenantStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class TenantSchemaPersistenceIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TenantScopeService tenantScopeService;
    @Autowired private TenantSchemaManager schemaManager;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private CatalogueRepository catalogueRepository;
    @Autowired private SafeguardRepository safeguardRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private GrantRepository grantRepository;
    @Autowired private ReceiptRepository receiptRepository;
    @Autowired private DecisionAuditRepository decisionAuditRepository;
    @Autowired private RightsRepository rightsRepository;
    @Autowired private PropagationRepository propagationRepository;

    @Test
    void wiresSpringDataJdbcRepositoriesForEveryModule() {
        assertThat(tenantRepository).isInstanceOf(JdbcTenantRepository.class);
        assertThat(catalogueRepository).isInstanceOf(JdbcCatalogueRepository.class);
        assertThat(safeguardRepository).isInstanceOf(JdbcSafeguardRepository.class);
        assertThat(noticeRepository).isInstanceOf(JdbcNoticeRepository.class);
        assertThat(grantRepository).isInstanceOf(JdbcGrantRepository.class);
        assertThat(receiptRepository).isInstanceOf(JdbcReceiptRepository.class);
        assertThat(decisionAuditRepository).isInstanceOf(JdbcDecisionAuditRepository.class);
        assertThat(rightsRepository).isInstanceOf(JdbcRightsRepository.class);
        assertThat(propagationRepository).isInstanceOf(JdbcPropagationRepository.class);
    }

    @Test
    void isolatesDataInDedicatedFlywayManagedSchemasPerTenant() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TenantId tenantA = TenantId.of("schema-a-" + suffix);
        TenantId tenantB = TenantId.of("schema-b-" + suffix);

        tenantScopeService.registerTenant(tenantA, "Schema Tenant A");
        tenantScopeService.registerTenant(tenantB, "Schema Tenant B");

        String schemaA = TenantSchemaNaming.schemaForTenant(tenantA);
        String schemaB = TenantSchemaNaming.schemaForTenant(tenantB);
        assertThat(schemaA).isNotEqualTo(schemaB);
        assertThat(schemaManager.isSchemaMigrated(tenantA)).isTrue();
        assertThat(schemaManager.isSchemaMigrated(tenantB)).isTrue();

        String storedSchemaA = jdbcTemplate.queryForObject(
                "SELECT schema_name FROM registry_global.tenants WHERE tenant_id = ?", String.class, tenantA.value());
        assertThat(storedSchemaA).isEqualTo(schemaA);

        registerActiveSafeguard(tenantA.value(), "hubject");
        mockMvc.perform(post("/api/v1/grants").header("X-Tenant-Id", tenantA.value())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_schema_001", "hubId", "hubject", "purposeCode",
                                "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated());

        Long grantsInA = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + schemaA + ".consent_grants", Long.class);
        Long grantsInB = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + schemaB + ".consent_grants", Long.class);
        Long receiptsInA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaA + ".consent_receipts", Long.class);
        Long migrationsInA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaA + ".flyway_schema_history WHERE success = TRUE", Long.class);

        assertThat(grantsInA).isEqualTo(1L);
        assertThat(grantsInB).isZero();
        assertThat(receiptsInA).isEqualTo(1L);
        assertThat(migrationsInA).isGreaterThanOrEqualTo(1L);
    }

    @Test
    void exercisesJdbcRepositoryUpsertsQueriesAndEdgeCasesAcrossTenantSchemas() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TenantId tenant = TenantId.of("repo-crud-" + suffix);
        Instant now = Instant.parse("2026-12-03T10:00:00Z");

        TenantRecord createdTenant = new TenantRecord(tenant, "CRUD Tenant", TenantStatus.ACTIVE, now);
        tenantRepository.save(createdTenant);
        tenantRepository.save(new TenantRecord(tenant, "CRUD Tenant Updated", TenantStatus.ACTIVE, now));
        assertThat(tenantRepository.findById(tenant)).get()
                .extracting(TenantRecord::displayName)
                .isEqualTo("CRUD Tenant Updated");
        assertThat(tenantRepository.findAll()).extracting(TenantRecord::tenantId).contains(tenant);
        assertThat(((JdbcTenantRepository) tenantRepository).findSchemaName(tenant))
                .contains(TenantSchemaNaming.schemaForTenant(tenant));

        RoamingHub customHub = new RoamingHub(tenant, "custom-hub", "Custom Hub", "DE", true, now);
        catalogueRepository.saveHub(customHub);
        catalogueRepository.saveHub(new RoamingHub(tenant, "custom-hub", "Custom Hub v2", "DE", false, now));
        assertThat(catalogueRepository.findHub(tenant, "CUSTOM-HUB")).get()
                .extracting(RoamingHub::displayName, RoamingHub::active)
                .containsExactly("Custom Hub v2", false);
        assertThat(catalogueRepository.findHub(tenant, null)).isEmpty();
        assertThat(catalogueRepository.findHubsByTenant(tenant))
                .extracting(RoamingHub::hubId)
                .contains("hubject", "custom-hub");

        ConsentPurpose customPurpose = new ConsentPurpose(tenant, "CUSTOM_PURPOSE", "Custom Purpose",
                "Custom purpose description", Set.of("OCPI_TOKEN_UID"), "EXPLICIT_CONSENT", "v1.0.0",
                "a".repeat(64), true, now);
        catalogueRepository.savePurpose(customPurpose);
        catalogueRepository.savePurpose(new ConsentPurpose(tenant, "CUSTOM_PURPOSE", "Custom Purpose v2",
                "Updated description", Set.of("OCPI_TOKEN_UID", "CONTRACT_ID"), "EXPLICIT_CONSENT", "v2.0.0",
                "b".repeat(64), true, now));
        assertThat(catalogueRepository.findPurpose(tenant, "custom_purpose")).get()
                .extracting(ConsentPurpose::title, ConsentPurpose::noticeVersion)
                .containsExactly("Custom Purpose v2", "v2.0.0");
        assertThat(catalogueRepository.findPurpose(tenant, null)).isEmpty();
        assertThat(catalogueRepository.findPurposesByTenant(tenant))
                .extracting(ConsentPurpose::purposeCode).contains("ROAMING_TOKEN_SYNC", "CUSTOM_PURPOSE");

        SafeguardRecord safeguard = new SafeguardRecord(UUID.randomUUID(), tenant, "hubject", "DE",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT, "SCC-CRUD-1", SafeguardStatus.ACTIVE,
                now.minusSeconds(3600), now.minusSeconds(1800), now.minusSeconds(3600),
                now.plusSeconds(86400), now);
        safeguardRepository.save(safeguard);
        safeguardRepository.save(safeguard.revoke(now.plusSeconds(60)));
        assertThat(safeguardRepository.findByTenantAndHub(tenant, "   ")).isEmpty();
        assertThat(safeguardRepository.findByTenantAndHub(tenant, null)).isEmpty();
        assertThat(safeguardRepository.findByTenant(tenant)).singleElement()
                .extracting(SafeguardRecord::status).isEqualTo(SafeguardStatus.REVOKED);

        UUID idempotentGrantId = UUID.randomUUID();
        GrantRepository.IdempotencyEntry grantEntry = new GrantRepository.IdempotencyEntry("fp-1", idempotentGrantId);
        grantRepository.saveIdempotencyEntry(tenant, "grant-key-1", grantEntry);
        grantRepository.saveIdempotencyEntry(tenant, "grant-key-1", grantEntry);
        assertThat(grantRepository.findIdempotencyEntry(tenant, "grant-key-1")).contains(grantEntry);
        assertThat(grantRepository.findByTenant(tenant)).isEmpty();
        assertThat(grantRepository.findRevocationEventsByTenant(tenant)).isEmpty();

        UUID idempotentNoticeId = UUID.randomUUID();
        NoticeRepository.IdempotencyEntry noticeEntry =
                new NoticeRepository.IdempotencyEntry("nfp-1", idempotentNoticeId);
        noticeRepository.saveIdempotencyEntry(tenant, "notice-key-1", noticeEntry);
        noticeRepository.saveIdempotencyEntry(tenant, "notice-key-1", noticeEntry);
        assertThat(noticeRepository.findIdempotencyEntry(tenant, "notice-key-1")).contains(noticeEntry);
        assertThat(noticeRepository.findByTenantAndPurpose(tenant, null)).isEmpty();
        assertThat(noticeRepository.findActiveByTenantPurposeAndLanguage(tenant, "ROAMING_TOKEN_SYNC", null))
                .isPresent();

        UUID idempotentRightsId = UUID.randomUUID();
        RightsRepository.IdempotencyEntry rightsEntry =
                new RightsRepository.IdempotencyEntry("rfp-1", idempotentRightsId);
        rightsRepository.saveIdempotencyEntry(tenant, "rights-key-1", rightsEntry);
        rightsRepository.saveIdempotencyEntry(tenant, "rights-key-1", rightsEntry);
        assertThat(rightsRepository.findIdempotencyEntry(tenant, "rights-key-1")).contains(rightsEntry);
        assertThat(rightsRepository.findByTenant(tenant)).isEmpty();

        assertThat(propagationRepository.findByTenant(tenant)).isEmpty();
        assertThat(propagationRepository.findByTenantAndGrantVersion(tenant, idempotentGrantId, 1)).isEmpty();
        UUID revEventId = UUID.randomUUID();
        PropagationTask hubTask = new PropagationTask(UUID.randomUUID(), tenant, idempotentGrantId, revEventId, 2,
                "drv_crud", "hubject", "ROAMING_TOKEN_SYNC", "WITHDRAW", PropagationStatus.ESCALATED, 2, 3, now,
                now.plusSeconds(900), now.plusSeconds(30), null, "timeout", null, "corr-multi", now.plusSeconds(60),
                true, now.plusSeconds(60), "SLA", now.plusSeconds(120));
        PropagationTask girTask = new PropagationTask(UUID.randomUUID(), tenant, idempotentGrantId, revEventId, 2,
                "drv_crud", "gireve", "ROAMING_TOKEN_SYNC", "WITHDRAW", PropagationStatus.PENDING, 0, 3, now,
                now.plusSeconds(900), null, null, null, null, "corr-gir", now);
        assertThat(propagationRepository.save(hubTask).taskId()).isEqualTo(hubTask.taskId());
        assertThat(propagationRepository.save(girTask).taskId()).isEqualTo(girTask.taskId());
        assertThat(propagationRepository.save(new PropagationTask(UUID.randomUUID(), tenant, idempotentGrantId,
                revEventId, 2, "drv_crud", "hubject", "ROAMING_TOKEN_SYNC", "WITHDRAW", PropagationStatus.PENDING,
                0, 3, now, now.plusSeconds(900), null, null, null, null, "corr-dup", now)).taskId())
                .isEqualTo(hubTask.taskId());
        assertThat(propagationRepository.findByTenantAndGrantVersionAndHub(tenant, idempotentGrantId, 2, " HUBJECT "))
                .get().satisfies(t -> {
                    assertThat(t.escalated()).isTrue();
                    assertThat(t.escalationReason()).isEqualTo("SLA");
                    assertThat(t.nextAttemptAt()).isNotNull();
                });
        assertThat(propagationRepository.findBySiblingCorrelation(
                tenant, " drv_crud ", "roaming_token_sync", "GIREVE", " corr-gir "))
                .get().extracting(PropagationTask::taskId).isEqualTo(girTask.taskId());
        assertThat(propagationRepository.findBySiblingCorrelation(
                tenant, "drv_crud", "ROAMING_TOKEN_SYNC", "gireve", " "))
                .isEmpty();

        ConsentReceipt receipt = new ConsentReceipt(ConsentReceipt.SCHEMA_VERSION, UUID.randomUUID(),
                idempotentGrantId, tenant.value(), 1, ReceiptStatus.ACTIVE, "tr", "TR", "EXPLICIT_OPT_IN",
                now, now, null, null, new ConsentReceipt.PiiPrincipal("drv_crud", "MOBILE_APP", "OIDC"),
                List.of(new ConsentReceipt.PiiController(
                        "ev-pnc", "EV PnC", "DATA_CONTROLLER", "TR", "https://privacy.example")),
                List.of(new ConsentReceipt.ServiceEntry("hubject", "Hubject",
                        List.of(new ConsentReceipt.PurposeSpecification("ROAMING_TOKEN_SYNC",
                                "Roaming Token Sync", "Token sync", "EXPLICIT_CONSENT", "EXPLICIT", "v1.0.0",
                                "a".repeat(64), Set.of("OCPI_TOKEN_UID"), List.of("DE"),
                                "https://privacy.example/withdraw")))),
                new ConsentReceipt.SafeguardReference(safeguard.safeguardId(), "hubject",
                        SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(), "DE", "SCC-CRUD-1",
                        now.minusSeconds(1800)),
                false, "https://privacy.example/notice",
                new ConsentReceipt.JwsMetadata("ES256", "kid-1", "consent-receipt+jws", "JCS",
                        "c".repeat(64), "hdr", "sig", "https://privacy.example/jwks", now));
        receiptRepository.save(receipt);
        receiptRepository.save(receipt);
        assertThat(receiptRepository.findAllByTenantAndGrant(tenant, idempotentGrantId)).hasSize(1);
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of("hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-SCHEMA-" + hubId, "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minusSeconds(3600).toString(), "kvkkNotifiedAt", now.minusSeconds(1800).toString(),
                "effectiveFrom", now.minusSeconds(3600).toString(), "expiresAt", now.plusSeconds(86400).toString()));

        mockMvc.perform(post("/api/v1/safeguards").header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated());
    }
}

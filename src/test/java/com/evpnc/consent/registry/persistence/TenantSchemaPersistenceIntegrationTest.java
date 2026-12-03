package com.evpnc.consent.registry.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.catalogue.CatalogueRepository;
import com.evpnc.consent.registry.catalogue.JdbcCatalogueRepository;
import com.evpnc.consent.registry.decision.DecisionAuditRepository;
import com.evpnc.consent.registry.decision.JdbcDecisionAuditRepository;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.JdbcGrantRepository;
import com.evpnc.consent.registry.notices.JdbcNoticeRepository;
import com.evpnc.consent.registry.notices.NoticeRepository;
import com.evpnc.consent.registry.propagation.JdbcPropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationRepository;
import com.evpnc.consent.registry.receipts.JdbcReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptRepository;
import com.evpnc.consent.registry.rights.JdbcRightsRepository;
import com.evpnc.consent.registry.rights.RightsRepository;
import com.evpnc.consent.registry.safeguards.JdbcSafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.tenancy.JdbcTenantRepository;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantRepository;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Instant;
import java.util.Map;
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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TenantScopeService tenantScopeService;

    @Autowired
    private TenantSchemaManager schemaManager;

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private CatalogueRepository catalogueRepository;

    @Autowired
    private SafeguardRepository safeguardRepository;

    @Autowired
    private NoticeRepository noticeRepository;

    @Autowired
    private GrantRepository grantRepository;

    @Autowired
    private ReceiptRepository receiptRepository;

    @Autowired
    private DecisionAuditRepository decisionAuditRepository;

    @Autowired
    private RightsRepository rightsRepository;

    @Autowired
    private PropagationRepository propagationRepository;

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
                "SELECT schema_name FROM registry_global.tenants WHERE tenant_id = ?",
                String.class,
                tenantA.value());
        assertThat(storedSchemaA).isEqualTo(schemaA);

        registerActiveSafeguard(tenantA.value(), "hubject");
        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA.value())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_schema_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated());

        Long grantsInA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaA + ".consent_grants",
                Long.class);
        Long grantsInB = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaB + ".consent_grants",
                Long.class);
        Long receiptsInA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaA + ".consent_receipts",
                Long.class);
        Long migrationsInA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schemaA + ".flyway_schema_history WHERE success = TRUE",
                Long.class);

        assertThat(grantsInA).isEqualTo(1L);
        assertThat(grantsInB).isZero();
        assertThat(receiptsInA).isEqualTo(1L);
        assertThat(migrationsInA).isGreaterThanOrEqualTo(1L);
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-SCHEMA-" + hubId,
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minusSeconds(3600).toString(),
                "kvkkNotifiedAt", now.minusSeconds(1800).toString(),
                "effectiveFrom", now.minusSeconds(3600).toString(),
                "expiresAt", now.plusSeconds(86400).toString()));

        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
    }
}

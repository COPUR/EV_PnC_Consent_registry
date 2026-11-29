package com.evpnc.consent.registry.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class MultiTenantIsolationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantScopeService tenantScopeService;

    @Test
    void tenantACannotReadRevokeGetReceiptOrEvaluateTenantBGrants() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tenantA = "tenant-a-" + suffix;
        String tenantB = "tenant-b-" + suffix;

        registerActiveSafeguard(tenantB, "hubject");

        String grantBodyB = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_tenant_b_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        MvcResult createB = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBodyB))
                .andExpect(status().isCreated())
                .andReturn();
        String grantIdB = objectMapper.readTree(createB.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(get("/api/v1/grants/" + grantIdB)
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GRANT_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(post("/api/v1/grants/" + grantIdB + "/revoke")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GRANT_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/grants/" + grantIdB + "/receipt")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECEIPT_NOT_FOUND"));

        String evalBDriver = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_tenant_b_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(evalBDriver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("NO_ACTIVE_GRANT"))
                .andExpect(jsonPath("$.failClosed").value(true));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBodyB))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_MISSING"));

        mockMvc.perform(get("/api/v1/grants/" + grantIdB)
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(evalBDriver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"))
                .andExpect(jsonPath("$.grantId").value(grantIdB));

        MvcResult auditAResult = mockMvc.perform(get("/api/v1/decisions/audit")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andReturn();
        assertThat(auditAResult.getResponse().getContentAsString()).doesNotContain(grantIdB);
    }

    @Test
    void rejectsMismatchedPrincipalTenantAndEnforcesDriverOwnership() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tenantA = "iso-a-" + suffix;
        String tenantB = "iso-b-" + suffix;
        registerActiveSafeguard(tenantA, "hubject");

        String createForDriver1 = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_owner_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Tenant-Id", tenantB)
                        .header("X-Principal-Id", "service:" + tenantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createForDriver1))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_PRINCIPAL_MISMATCH"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Tenant-Id", tenantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createForDriver1))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_PRINCIPAL_MISMATCH"));

        MvcResult created = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_owner_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createForDriver1))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(get("/api/v1/grants/" + grantId)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipt")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_owner_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hubId\":\"gireve\",\"mechanism\":\"ADEQUACY_DECISION\","
                                + "\"contractReference\":\"ref\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipt")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_owner_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.piiPrincipal.driverRef").value("drv_owner_001"));
    }

    @Test
    void blocksAccessToSuspendedTenantAcrossEndpoints() throws Exception {
        String tenant = "suspended-" + UUID.randomUUID().toString().substring(0, 8);
        tenantScopeService.registerTenant(TenantId.of(tenant), "Suspended eMSP");
        tenantScopeService.suspendTenant(TenantId.of(tenant));

        mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverRef\":\"drv_susp_1\",\"hubId\":\"hubject\","
                                + "\"purposeCode\":\"ROAMING_TOKEN_SYNC\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-ISO-" + hubId,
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

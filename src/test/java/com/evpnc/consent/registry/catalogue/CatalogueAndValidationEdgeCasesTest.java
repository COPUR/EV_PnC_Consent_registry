package com.evpnc.consent.registry.catalogue;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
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
class CatalogueAndValidationEdgeCasesTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void rejectsMissingOrInvalidTenantAndRoleHeaders() throws Exception {
        mockMvc.perform(get("/api/v1/grants"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TENANT_HEADER_MISSING"));

        mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", "invalid tenant!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TENANT_ID_INVALID"));

        mockMvc.perform(get("/api/v1/grants")
                        .header("X-Tenant-Id", "tr-emsp-valid")
                        .header("X-Principal-Role", "UNKNOWN_ROLE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_ROLE_INVALID"));
    }

    @Test
    void rejectsInactiveCatalogueEntriesPastExpiryAndAllowsReconsentAfterRevocation() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tenantA = "edge-a-" + suffix;
        String tenantB = "edge-b-" + suffix;

        mockMvc.perform(post("/api/v1/catalogue/hubs")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "hubId", "hub-disabled",
                                "displayName", "Disabled Hub",
                                "jurisdictionCountry", "DE",
                                "active", false))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(false));

        mockMvc.perform(post("/api/v1/catalogue/purposes")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "DISABLED_PURPOSE",
                                "title", "Disabled Purpose",
                                "description", "Inactive purpose",
                                "dataCategories", Set.of("TOKEN_UID"),
                                "noticeContentHash", "sha256:disabled",
                                "active", false))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(false));

        registerActiveSafeguard(tenantA, "hubject");

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_edge_001",
                                "hubId", "hub-disabled",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("HUB_INACTIVE"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_edge_001",
                                "hubId", "hubject",
                                "purposeCode", "DISABLED_PURPOSE"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PURPOSE_INACTIVE"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_edge_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "expiresAt", Instant.now().minusSeconds(60).toString()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("GRANT_EXPIRY_INVALID"));

        mockMvc.perform(get("/api/v1/safeguards/hubject")
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_NOT_FOUND"));

        MvcResult firstCreate = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconsent_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated())
                .andReturn();
        String firstGrantId = objectMapper.readTree(firstCreate.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/grants/" + firstGrantId + "/revoke")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        MvcResult secondCreate = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconsent_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated())
                .andReturn();
        String secondGrantId = objectMapper.readTree(secondCreate.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconsent_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"))
                .andExpect(jsonPath("$.grantId").value(secondGrantId));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverRef\":\"drv_reconsent_001\",\"hubId\":\"\","
                                + "\"purposeCode\":\"ROAMING_TOKEN_SYNC\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("HUB_ID_MISSING"));
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.ADEQUACY_DECISION.name(),
                "contractReference", "ADQ-EDGE-" + hubId,
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minusSeconds(3600).toString(),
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

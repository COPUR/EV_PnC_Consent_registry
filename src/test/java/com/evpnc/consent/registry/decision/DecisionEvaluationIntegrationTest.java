package com.evpnc.consent.registry.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DecisionEvaluationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void evaluatesPermitAndDenyPathsWithHashChainedAuditOutput() throws Exception {
        String tenant = "decision-" + UUID.randomUUID().toString().substring(0, 8);
        registerActiveSafeguard(tenant, "hubject", SafeguardMechanism.KVKK_STANDARD_CONTRACT);

        String grantBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_decision_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "dataCategories", Set.of("OCPI_TOKEN_UID")));

        MvcResult grantRes = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(grantRes.getResponse().getContentAsString())
                .get("grantId").asString();

        String permitEval = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_decision_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "requestedDataCategories", Set.of("OCPI_TOKEN_UID")));

        MvcResult permitRes = mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Correlation-Id", "corr-decision-permit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(permitEval))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", "corr-decision-permit"))
                .andExpect(jsonPath("$.outcome").value("PERMIT"))
                .andExpect(jsonPath("$.reasonCode").value("GRANT_AND_SAFEGUARD_VALID"))
                .andExpect(jsonPath("$.failClosed").value(false))
                .andExpect(jsonPath("$.grantId").value(grantId))
                .andExpect(jsonPath("$.safeguardId").isNotEmpty())
                .andExpect(jsonPath("$.ttlSeconds").value(900))
                .andReturn();
        assertThat(permitRes.getResponse().getHeader("Cache-Control"))
                .contains("max-age=900")
                .contains("private");

        String wrongPurposeEval = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_decision_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_SESSION_AUTH"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(wrongPurposeEval))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("PURPOSE_NOT_CONSENTED"))
                .andExpect(jsonPath("$.failClosed").value(true))
                .andExpect(jsonPath("$.ttlSeconds").value(0));

        String unconsentedCategoryEval = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_decision_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "requestedDataCategories", Set.of("CONTRACT_ID")));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unconsentedCategoryEval))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("DATA_CATEGORY_NOT_CONSENTED"))
                .andExpect(jsonPath("$.failClosed").value(true));

        String noGrantEval = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_unknown_driver",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noGrantEval))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("NO_ACTIVE_GRANT"))
                .andExpect(jsonPath("$.failClosed").value(true));

        mockMvc.perform(post("/api/v1/safeguards/hubject/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(permitEval))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("NO_VALID_SAFEGUARD"))
                .andExpect(jsonPath("$.failClosed").value(true));

        MvcResult auditRes = mockMvc.perform(get("/api/v1/decisions/audit")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andReturn();

        JsonNode records = objectMapper.readTree(auditRes.getResponse().getContentAsString());
        assertThat(records.get(0).get("sequenceNumber").asLong()).isEqualTo(1L);
        assertThat(records.get(0).get("prevHash").asString())
                .isEqualTo(InMemoryDecisionAuditRepository.GENESIS_PREV_HASH);
        assertThat(records.get(0).get("outcome").asString()).isEqualTo("PERMIT");

        for (int i = 1; i < records.size(); i++) {
            assertThat(records.get(i).get("sequenceNumber").asLong()).isEqualTo(i + 1L);
            assertThat(records.get(i).get("prevHash").asString())
                    .isEqualTo(records.get(i - 1).get("recordHash").asString());
            assertThat(records.get(i).get("outcome").asString()).isEqualTo("DENY");
        }
    }

    private void registerActiveSafeguard(
            String tenant,
            String hubId,
            SafeguardMechanism mechanism) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", mechanism.name(),
                "contractReference", "SCC-DEC-" + hubId,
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

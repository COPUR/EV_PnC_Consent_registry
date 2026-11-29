package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
class GrantLifecycleIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createsActiveGrantWithPinnedNoticeAndReceipt() throws Exception {
        String tenant = uniqueTenant("grant-create");
        registerActiveSafeguard(tenant, "hubject", SafeguardMechanism.KVKK_STANDARD_CONTRACT);

        String requestBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "dataCategories", Set.of("OCPI_TOKEN_UID", "CONTRACT_ID"),
                "language", "tr",
                "expiresAt", Instant.now().plusSeconds(86400).toString()));

        MvcResult result = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-create-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(header().string("ETag", "\"v1\""))
                .andExpect(jsonPath("$.tenantId").value(tenant))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.hubId").value("hubject"))
                .andExpect(jsonPath("$.purposeCode").value("ROAMING_TOKEN_SYNC"))
                .andExpect(jsonPath("$.noticeVersion").value("v1.0.0"))
                .andExpect(jsonPath("$.safeguardId").isNotEmpty())
                .andExpect(jsonPath("$.latestReceiptId").isNotEmpty())
                .andReturn();

        JsonNode created = objectMapper.readTree(result.getResponse().getContentAsString());
        String grantId = created.get("grantId").asString();

        mockMvc.perform(get("/api/v1/grants/" + grantId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grantId").value(grantId))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void rejectsUnknownPurposeAndInvalidCategoriesWithProblemDetails() throws Exception {
        String tenant = uniqueTenant("grant-purpose");
        registerActiveSafeguard(tenant, "hubject", SafeguardMechanism.KVKK_STANDARD_CONTRACT);

        String unknownPurpose = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_002",
                "hubId", "hubject",
                "purposeCode", "NON_EXISTENT_PURPOSE"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownPurpose))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("PURPOSE_NOT_FOUND"))
                .andExpect(jsonPath("$.instance").value("/api/v1/grants"))
                .andExpect(jsonPath("$.detail").isNotEmpty());

        String badCategory = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_002",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "dataCategories", Set.of("UNALLOWED_CATEGORY")));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badCategory))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DATA_CATEGORY_NOT_ALLOWED"));

        String badHash = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_002",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "noticeContentHash", "sha256:00000000"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badHash))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NOTICE_HASH_MISMATCH"));
    }

    @Test
    void rejectsMissingOrUnapprovedSafeguards() throws Exception {
        String tenant = uniqueTenant("grant-safeguard");

        String missingSafeguardBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_003",
                "hubId", "gireve",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingSafeguardBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_MISSING"));

        registerSafeguard(
                tenant,
                "hubject",
                SafeguardMechanism.DOMESTIC_TR,
                SafeguardStatus.ACTIVE);

        String domesticOnCrossBorder = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_003",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(domesticOnCrossBorder))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_UNAPPROVED"));

        registerSafeguard(
                tenant,
                "eclearing",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                SafeguardStatus.PENDING);

        String pendingSafeguard = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_003",
                "hubId", "eclearing",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pendingSafeguard))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_PENDING"));

        registerSafeguard(
                tenant,
                "tr-bilateral",
                SafeguardMechanism.EXPLICIT_INCIDENTAL_CONSENT,
                SafeguardStatus.ACTIVE);

        String incidentalSafeguard = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_003",
                "hubId", "tr-bilateral",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(incidentalSafeguard))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_UNAPPROVED"));

        registerSafeguard(
                tenant,
                "tr-bilateral",
                SafeguardMechanism.DOMESTIC_TR,
                SafeguardStatus.ACTIVE);

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(incidentalSafeguard))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.safeguardMechanism").value("DOMESTIC_TR"));
    }

    @Test
    void revokesGrantImmediatelyIsIdempotentAndDeniesSubsequentDecision() throws Exception {
        String tenant = uniqueTenant("grant-revoke");
        registerActiveSafeguard(tenant, "hubject", SafeguardMechanism.ADEQUACY_DECISION);

        String grantBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_004",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        MvcResult createResult = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString());
        String grantId = created.get("grantId").asString();
        String originalReceiptId = created.get("latestReceiptId").asString();

        String evalBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_004",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "requestedDataCategories", Set.of("OCPI_TOKEN_UID")));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(evalBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"))
                .andExpect(jsonPath("$.reasonCode").value("GRANT_AND_SAFEGUARD_VALID"));

        String revokeKey = "idem-revoke-" + UUID.randomUUID();
        String revokeBody = objectMapper.writeValueAsString(Map.of(
                "reasonCode", "USER_WITHDREW_CONSENT",
                "initiatedBy", "DATA_SUBJECT",
                "reasonDetail", "Driver disabled roaming in mobile app"));

        MvcResult revokeResult = mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", revokeKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(revokeBody))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v2\""))
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.revokedAt").isNotEmpty())
                .andExpect(jsonPath("$.revocationReason").value("USER_WITHDREW_CONSENT"))
                .andReturn();

        JsonNode revokedNode = objectMapper.readTree(revokeResult.getResponse().getContentAsString());
        assertThat(revokedNode.get("latestReceiptId").asString()).isNotEqualTo(originalReceiptId);

        MvcResult replayResult = mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", revokeKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(revokeBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andReturn();

        JsonNode replayedNode = objectMapper.readTree(replayResult.getResponse().getContentAsString());
        assertThat(replayedNode.get("revokedAt").asString())
                .isEqualTo(revokedNode.get("revokedAt").asString());
        assertThat(replayedNode.get("latestReceiptId").asString())
                .isEqualTo(revokedNode.get("latestReceiptId").asString());

        String conflictBody = objectMapper.writeValueAsString(Map.of(
                "reasonCode", "DPO_ORDER",
                "initiatedBy", "DPO"));

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", revokeKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(conflictBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(evalBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("GRANT_REVOKED"))
                .andExpect(jsonPath("$.failClosed").value(true))
                .andExpect(jsonPath("$.ttlSeconds").value(0));
    }

    @Test
    void enforcesCreateIdempotencyConflictAndTranslatesTransportErrors() throws Exception {
        String tenant = uniqueTenant("grant-idem");
        registerActiveSafeguard(tenant, "hubject", SafeguardMechanism.KVKK_STANDARD_CONTRACT);

        String idemKey = "idem-create-" + UUID.randomUUID();
        String firstBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_005",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        MvcResult first = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstBody))
                .andExpect(status().isCreated())
                .andReturn();
        String firstId = objectMapper.readTree(first.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grantId").value(firstId));

        String differentBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_test_driver_999",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{malformed-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));

        mockMvc.perform(get("/api/v1/grants/not-a-uuid")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    private void registerActiveSafeguard(
            String tenant,
            String hubId,
            SafeguardMechanism mechanism) throws Exception {
        registerSafeguard(tenant, hubId, mechanism, SafeguardStatus.ACTIVE);
    }

    private void registerSafeguard(
            String tenant,
            String hubId,
            SafeguardMechanism mechanism,
            SafeguardStatus status) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", mechanism.name(),
                "contractReference", "SCC-2026-" + hubId,
                "status", status.name(),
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

    private static String uniqueTenant(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

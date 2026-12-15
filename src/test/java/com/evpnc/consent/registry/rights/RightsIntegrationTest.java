package com.evpnc.consent.registry.rights;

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
class RightsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void resolvingErasureAutomaticallyRevokesAllActiveDriverGrantsEnqueuesPropagationAndDeniesPdp()
            throws Exception {
        String tenant = uniqueTenant("rights-erasure");
        registerActiveSafeguard(tenant, "hubject");
        registerActiveSafeguard(tenant, "gireve");

        String grantHubjectId = createGrant(tenant, "drv_erasure_001", "hubject", "ROAMING_TOKEN_SYNC");
        String grantGireveId = createGrant(tenant, "drv_erasure_001", "gireve", "ROAMING_SESSION_AUTH");
        String otherDriverGrantId = createGrant(tenant, "drv_other_002", "hubject", "ROAMING_TOKEN_SYNC");

        String submitBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_erasure_001",
                "rightType", "ERASURE",
                "reason", "Driver requests full KVKK Art. 11 erasure",
                "preferredLanguage", "tr",
                "channel", "MOBILE_APP"));

        MvcResult submitRes = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_erasure_001")
                        .header("Idempotency-Key", "idem-rights-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(header().string("ETag", "\"v1\""))
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.rightType").value("ERASURE"))
                .andExpect(jsonPath("$.revokedGrantIds.length()").value(0))
                .andReturn();

        JsonNode created = objectMapper.readTree(submitRes.getResponse().getContentAsString());
        String requestId = created.get("requestId").asString();
        Instant submittedAt = Instant.parse(created.get("submittedAt").asString());
        Instant targetDueAt = Instant.parse(created.get("targetDueAt").asString());
        Instant legalDueAt = Instant.parse(created.get("legalDueAt").asString());
        assertThat(targetDueAt).isEqualTo(submittedAt.plus(RightsRequest.TARGET_SLA));
        assertThat(legalDueAt).isEqualTo(submittedAt.plus(RightsRequest.LEGAL_SLA));

        mockMvc.perform(post("/api/v1/rights/requests/" + requestId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_erasure_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        String resolveBody = objectMapper.writeValueAsString(Map.of(
                "status", "RESOLVED",
                "resolutionSummary", "Erased driver roaming consent grants and queued hub invalidation"));

        MvcResult resolveRes = mockMvc.perform(post("/api/v1/rights/requests/" + requestId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("X-Principal-Id", "dpo_reviewer_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(resolveBody))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v2\""))
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.handledBy").value("dpo_reviewer_01"))
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty())
                .andExpect(jsonPath("$.revokedGrantIds.length()").value(2))
                .andReturn();

        JsonNode resolvedNode = objectMapper.readTree(resolveRes.getResponse().getContentAsString());
        assertThat(resolvedNode.get("revokedGrantIds").toString())
                .contains(grantHubjectId)
                .contains(grantGireveId);

        mockMvc.perform(get("/api/v1/grants/" + grantHubjectId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.revocationReason").value("DPO_ORDER"));

        mockMvc.perform(get("/api/v1/grants/" + grantGireveId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(get("/api/v1/grants/" + otherDriverGrantId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_erasure_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("GRANT_REVOKED"));

        mockMvc.perform(get("/api/v1/propagation/tasks?status=PENDING")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void withdrawalRevokesTargetedGrantAndNonRevokingRightsKeepGrantsActive() throws Exception {
        String tenant = uniqueTenant("rights-withdraw");
        registerActiveSafeguard(tenant, "hubject");
        registerActiveSafeguard(tenant, "gireve");

        String targetedGrant = createGrant(tenant, "drv_withdraw_001", "hubject", "ROAMING_TOKEN_SYNC");
        String untouchedGrant = createGrant(tenant, "drv_withdraw_001", "gireve", "ROAMING_SESSION_AUTH");

        MvcResult accessSubmit = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_withdraw_001",
                                "rightType", "ACCESS",
                                "reason", "Requesting data export"))))
                .andExpect(status().isCreated())
                .andReturn();
        String accessReqId = objectMapper.readTree(accessSubmit.getResponse().getContentAsString())
                .get("requestId").asString();

        mockMvc.perform(post("/api/v1/rights/requests/" + accessReqId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"resolutionSummary\":\"Export delivered\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedGrantIds.length()").value(0));

        mockMvc.perform(get("/api/v1/grants/" + targetedGrant)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        MvcResult withdrawSubmit = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_withdraw_001",
                                "rightType", "WITHDRAWAL",
                                "targetGrantIds", Set.of(targetedGrant),
                                "reason", "Withdraw consent for hubject only"))))
                .andExpect(status().isCreated())
                .andReturn();
        String withdrawReqId = objectMapper.readTree(withdrawSubmit.getResponse().getContentAsString())
                .get("requestId").asString();

        mockMvc.perform(post("/api/v1/rights/requests/" + withdrawReqId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\",\"resolutionSummary\":\"Reviewing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.revokedGrantIds.length()").value(0));

        mockMvc.perform(post("/api/v1/rights/requests/" + withdrawReqId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"resolutionSummary\":\"Withdrawn\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.revokedGrantIds.length()").value(1))
                .andExpect(jsonPath("$.revokedGrantIds[0]").value(targetedGrant));

        mockMvc.perform(get("/api/v1/grants/" + targetedGrant)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.revocationReason").value("USER_WITHDREW_CONSENT"));

        mockMvc.perform(get("/api/v1/grants/" + untouchedGrant)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/rights/requests/" + withdrawReqId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RIGHTS_REQUEST_ALREADY_CLOSED"));
    }

    @Test
    void enforcesMultiTenantIsolationAndDriverOwnershipForRightsRequests() throws Exception {
        String tenantA = uniqueTenant("rights-iso-a");
        String tenantB = uniqueTenant("rights-iso-b");
        registerActiveSafeguard(tenantA, "hubject");
        registerActiveSafeguard(tenantB, "hubject");

        String grantA = createGrant(tenantA, "drv_shared_ref", "hubject", "ROAMING_TOKEN_SYNC");
        String grantB = createGrant(tenantB, "drv_shared_ref", "hubject", "ROAMING_TOKEN_SYNC");

        MvcResult reqResA = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_shared_ref")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_shared_ref",
                                "rightType", "ERASURE"))))
                .andExpect(status().isCreated())
                .andReturn();
        String reqIdA = objectMapper.readTree(reqResA.getResponse().getContentAsString())
                .get("requestId").asString();

        mockMvc.perform(get("/api/v1/rights/requests/" + reqIdA)
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RIGHTS_REQUEST_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(post("/api/v1/rights/requests/" + reqIdA + "/resolve")
                        .header("X-Tenant-Id", tenantB)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RIGHTS_REQUEST_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/rights/requests/" + reqIdA)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_intruder_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(post("/api/v1/rights/requests/" + reqIdA + "/resolve")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedGrantIds[0]").value(grantA));

        mockMvc.perform(get("/api/v1/grants/" + grantB)
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void accessExportIncludesBoundedGrantsReceiptsAndPendingMaterialReconfirmations() throws Exception {
        String tenant = uniqueTenant("rights-export");
        registerActiveSafeguard(tenant, "hubject");
        String grantId = createGrant(tenant, "drv_export_001", "hubject", "ROAMING_TOKEN_SYNC");

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("X-Principal-Id", "dpo_notice_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.1.0",
                                "language", "tr",
                                "title", "Material Export Notice",
                                "content", "Materially updated third-country transfer notice.",
                                "materialChange", true))))
                .andExpect(status().isCreated());

        MvcResult accessRes = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_export_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_export_001",
                                "rightType", "ACCESS",
                                "reason", "KVKK Art. 11 export request"))))
                .andExpect(status().isCreated())
                .andReturn();
        String requestId = objectMapper.readTree(accessRes.getResponse().getContentAsString())
                .get("requestId").asString();

        mockMvc.perform(get("/api/v1/rights/requests/" + requestId + "/export")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_intruder_002"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(get("/api/v1/rights/requests/" + requestId + "/export")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_export_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(requestId))
                .andExpect(jsonPath("$.driverRef").value("drv_export_001"))
                .andExpect(jsonPath("$.rightType").value("ACCESS"))
                .andExpect(jsonPath("$.targetSlaDays").value(7))
                .andExpect(jsonPath("$.legalMaxSlaDays").value(30))
                .andExpect(jsonPath("$.grants.length()").value(1))
                .andExpect(jsonPath("$.grants[0].grantId").value(grantId))
                .andExpect(jsonPath("$.receipts.length()").value(1))
                .andExpect(jsonPath("$.pendingReconfirmations.length()").value(1))
                .andExpect(jsonPath("$.pendingReconfirmations[0].activeNoticeVersion").value("v2.1.0"));
    }

    @Test
    void slaSummaryReportsSevenDayTargetAndThirtyDayLegalComplianceWithRoleGuard() throws Exception {
        String tenant = uniqueTenant("rights-sla");
        MvcResult createdRes = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_sla_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_sla_001",
                                "rightType", "RECTIFICATION",
                                "preferredLanguage", "tr",
                                "reason", "Correct preferred language to en"))))
                .andExpect(status().isCreated())
                .andReturn();
        Instant submittedAt = Instant.parse(objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .get("submittedAt").asString());

        mockMvc.perform(get("/api/v1/rights/requests/sla-summary")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_sla_001"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(get("/api/v1/rights/requests/sla-summary")
                        .queryParam("asOf", submittedAt.plusSeconds(10L * 86400L).toString())
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetSlaDays").value(7))
                .andExpect(jsonPath("$.legalMaxSlaDays").value(30))
                .andExpect(jsonPath("$.totalEvaluated").value(1))
                .andExpect(jsonPath("$.openCount").value(1))
                .andExpect(jsonPath("$.breachingTarget7DayCount").value(1))
                .andExpect(jsonPath("$.withinLegal30DayCount").value(1))
                .andExpect(jsonPath("$.breachingLegal30DayCount").value(0));

        mockMvc.perform(get("/api/v1/rights/requests/sla-summary")
                        .queryParam("asOf", submittedAt.plusSeconds(31L * 86400L).toString())
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.breachingLegal30DayCount").value(1));
    }

    private String createGrant(
            String tenant,
            String driverRef,
            String hubId,
            String purposeCode) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driverRef,
                                "hubId", hubId,
                                "purposeCode", purposeCode))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("grantId").asString();
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-RIGHTS-" + hubId,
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

    private static String uniqueTenant(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

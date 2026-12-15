package com.evpnc.consent.registry.notices;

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
class NoticesIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NoticeService noticeService;

    @Test
    void seedsDefaultNoticesAlignedWithCatalogueAndVerifiesCanonicalHash() throws Exception {
        String tenant = uniqueTenant("notice-seed");

        MvcResult noticesRes = mockMvc.perform(get("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reader_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andReturn();

        MvcResult purposesRes = mockMvc.perform(get("/api/v1/catalogue/purposes")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode notices = objectMapper.readTree(noticesRes.getResponse().getContentAsString());
        JsonNode purposes = objectMapper.readTree(purposesRes.getResponse().getContentAsString());

        JsonNode tokenNotice = findByField(notices, "purposeCode", "ROAMING_TOKEN_SYNC");
        JsonNode tokenPurpose = findByField(purposes, "purposeCode", "ROAMING_TOKEN_SYNC");
        assertThat(tokenNotice).isNotNull();
        assertThat(tokenPurpose).isNotNull();
        assertThat(tokenNotice.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(tokenNotice.get("noticeVersion").asString())
                .isEqualTo(tokenPurpose.get("noticeVersion").asString());
        assertThat(tokenNotice.get("contentHash").asString())
                .isEqualTo(tokenPurpose.get("noticeContentHash").asString());

        String computed = noticeService.calculateCanonicalHash(
                tokenNotice.get("purposeCode").asString(),
                tokenNotice.get("noticeVersion").asString(),
                tokenNotice.get("language").asString(),
                tokenNotice.get("title").asString(),
                tokenNotice.get("content").asString());
        assertThat(computed).isEqualTo(tokenNotice.get("contentHash").asString());

        String noticeId = tokenNotice.get("noticeId").asString();
        mockMvc.perform(get("/api/v1/notices/" + noticeId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reader_001"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v1.0.0\""))
                .andExpect(jsonPath("$.noticeId").value(noticeId))
                .andExpect(jsonPath("$.tenantId").value(tenant));
    }

    @Test
    void publishesNewVersionSupersedesPriorAndPinsNewHashOnGrants() throws Exception {
        String tenant = uniqueTenant("notice-pub");
        registerActiveSafeguard(tenant, "hubject");

        String newContent = "Updated KVKK Art. 10 roaming notice for token synchronization.\nIncludes v2 terms.";
        String expectedHash = noticeService.calculateCanonicalHash(
                "ROAMING_TOKEN_SYNC",
                "v2.0.0",
                "tr",
                "Roaming Token Sync Notice v2",
                newContent);

        String publishBody = objectMapper.writeValueAsString(Map.of(
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "noticeVersion", "v2.0.0",
                "language", "tr",
                "title", "Roaming Token Sync Notice v2",
                "content", newContent,
                "contentHash", expectedHash));

        String idemKey = "idem-notice-" + UUID.randomUUID();
        MvcResult pubResult = mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("X-Principal-Id", "dpo_lead_01")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publishBody))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(header().string("ETag", "\"v2.0.0\""))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.contentHash").value(expectedHash))
                .andExpect(jsonPath("$.publishedBy").value("dpo_lead_01"))
                .andReturn();
        String v2Id = objectMapper.readTree(pubResult.getResponse().getContentAsString())
                .get("noticeId").asString();

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publishBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.noticeId").value(v2Id));

        String conflictBody = objectMapper.writeValueAsString(Map.of(
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "noticeVersion", "v2.0.1",
                "language", "tr",
                "title", "Different Notice",
                "content", "Changed body"));
        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(conflictBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mockMvc.perform(get("/api/v1/notices?purposeCode=ROAMING_TOKEN_SYNC&status=SUPERSEDED")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].noticeVersion").value("v1.0.0"))
                .andExpect(jsonPath("$[0].status").value("SUPERSEDED"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_notice_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v1.0.0"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NOTICE_VERSION_MISMATCH"));

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_notice_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "noticeContentHash", expectedHash))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.noticeVersion").value("v2.0.0"))
                .andExpect(jsonPath("$.noticeContentHash").value(expectedHash));
    }

    @Test
    void enforcesRoleAuthorizationHashVerificationAndMultiTenantIsolation() throws Exception {
        String tenantA = uniqueTenant("notice-a");
        String tenantB = uniqueTenant("notice-b");

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_attacker")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v9.0.0",
                                "title", "Unauthorized",
                                "content", "Should be rejected"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "title", "Tampered Hash Test",
                                "content", "Real body",
                                "contentHash", "sha256:" + "0".repeat(64)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NOTICE_HASH_MISMATCH"));

        MvcResult createdA = mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "language", "tr",
                                "title", "Tenant A Notice",
                                "content", "Tenant A specific legal text"))))
                .andExpect(status().isCreated())
                .andReturn();
        String noticeIdA = objectMapper.readTree(createdA.getResponse().getContentAsString())
                .get("noticeId").asString();

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "language", "tr",
                                "title", "Duplicate Version",
                                "content", "Duplicate text"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOTICE_VERSION_EXISTS"));

        mockMvc.perform(get("/api/v1/notices/" + noticeIdA)
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTICE_NOT_FOUND"));

        MvcResult listB = mockMvc.perform(get("/api/v1/notices")
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andReturn();
        assertThat(listB.getResponse().getContentAsString()).doesNotContain(noticeIdA);
        JsonNode tokenNoticeB = findByField(
                objectMapper.readTree(listB.getResponse().getContentAsString()),
                "purposeCode",
                "ROAMING_TOKEN_SYNC");
        assertThat(tokenNoticeB).isNotNull();
        assertThat(tokenNoticeB.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(tokenNoticeB.get("noticeVersion").asString()).isEqualTo("v1.0.0");

        ConsentNotice tampered = new ConsentNotice(
                UUID.randomUUID(),
                com.evpnc.consent.registry.tenancy.TenantId.of(tenantA),
                "ROAMING_TOKEN_SYNC",
                "v3.0.0",
                "tr",
                "Title",
                "Content",
                "sha256:" + "a".repeat(64),
                NoticeStatus.ACTIVE,
                "dpo_01",
                Instant.now(),
                Instant.now());
        assertThat(noticeService.verifyNoticeHash(tampered)).isFalse();
    }

    @Test
    void materialNoticeUpdateFlagsDriverGrantsForReconfirmationAndBlocksPdpUntilReconfirmed()
            throws Exception {
        String tenant = uniqueTenant("notice-reconfirm");
        registerActiveSafeguard(tenant, "hubject");

        MvcResult grantRes = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reconfirm_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconfirm_01",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "language", "tr"))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdGrant = objectMapper.readTree(grantRes.getResponse().getContentAsString());
        String grantId = createdGrant.get("grantId").asString();
        assertThat(createdGrant.get("noticeVersion").asString()).isEqualTo("v1.0.0");

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconfirm_01",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"));

        MvcResult publishedRes = mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("X-Principal-Id", "dpo_notice_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "language", "tr",
                                "title", "Updated Roaming Notice",
                                "content", "Materially expanded cross-border processor disclosures.",
                                "materialChange", true))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.materialChange").value(true))
                .andReturn();
        String newNoticeId = objectMapper.readTree(publishedRes.getResponse().getContentAsString())
                .get("noticeId").asString();

        mockMvc.perform(get("/api/v1/grants/reconfirmations")
                        .queryParam("driverRef", "drv_reconfirm_01")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_intruder_99"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(get("/api/v1/grants/reconfirmations")
                        .queryParam("driverRef", "drv_reconfirm_01")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reconfirm_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.driverRef").value("drv_reconfirm_01"))
                .andExpect(jsonPath("$.pendingCount").value(1))
                .andExpect(jsonPath("$.grants[0].grantId").value(grantId))
                .andExpect(jsonPath("$.grants[0].activeNoticeId").value(newNoticeId))
                .andExpect(jsonPath("$.grants[0].grantedNoticeVersion").value("v1.0.0"))
                .andExpect(jsonPath("$.grants[0].activeNoticeVersion").value("v2.0.0"))
                .andExpect(jsonPath("$.grants[0].materialChange").value(true));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconfirm_01",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("MATERIAL_NOTICE_RECONFIRMATION_REQUIRED"));

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_intruder_99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        String idemKey = "idem-reconfirm-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reconfirm_01")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v2\""))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.noticeVersion").value("v2.0.0"));

        mockMvc.perform(get("/api/v1/grants/reconfirmations")
                        .queryParam("driverRef", "drv_reconfirm_01")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_reconfirm_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingCount").value(0));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_reconfirm_01",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"));
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-NOTICE-" + hubId,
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

    private static JsonNode findByField(JsonNode array, String field, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.get(field).asString())) {
                return item;
            }
        }
        return null;
    }

    private static String uniqueTenant(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

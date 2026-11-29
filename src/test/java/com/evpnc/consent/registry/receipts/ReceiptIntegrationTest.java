package com.evpnc.consent.registry.receipts;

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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class ReceiptIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ReceiptSigningService receiptSigningService;

    @Test
    void issuesVerifiableActiveAndRevokedSignedReceipts() throws Exception {
        String tenant = "receipt-" + UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();

        String safeguardPayload = objectMapper.writeValueAsString(Map.of(
                "hubId", "hubject",
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "KVKK-SCC-REC-001",
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minusSeconds(3600).toString(),
                "kvkkNotifiedAt", now.minusSeconds(1800).toString(),
                "effectiveFrom", now.minusSeconds(3600).toString(),
                "expiresAt", now.plusSeconds(86400).toString()));

        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(safeguardPayload))
                .andExpect(status().isCreated());

        String grantPayload = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_receipt_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_SESSION_AUTH",
                "source", "MOBILE_APP",
                "collectionMethod", "LAYERED_CONSENT_SCREEN",
                "language", "tr"));

        MvcResult createResult = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantPayload))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("grantId").asString();

        MvcResult activeReceiptResult = mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipt")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v1\""))
                .andExpect(jsonPath("$.schemaVersion").value("ISO/IEC TS 27560:2023"))
                .andExpect(jsonPath("$.grantId").value(grantId))
                .andExpect(jsonPath("$.tenantId").value(tenant))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.jws.alg").value("ES256"))
                .andExpect(jsonPath("$.jws.typ").value("consent-receipt+jws"))
                .andExpect(jsonPath("$.jws.canonicalization").value("RFC8785_JCS"))
                .andExpect(jsonPath("$.safeguard.hubId").value("hubject"))
                .andReturn();

        assertThat(activeReceiptResult.getResponse().getHeader("Cache-Control"))
                .contains("no-store")
                .contains("private");

        ConsentReceipt activeReceipt = objectMapper.readValue(
                activeReceiptResult.getResponse().getContentAsString(),
                ConsentReceipt.class);
        assertThat(receiptSigningService.verify(activeReceipt)).isTrue();
        assertThat(activeReceipt.revokedAt()).isNull();

        ConsentReceipt tamperedReceipt = new ConsentReceipt(
                activeReceipt.schemaVersion(),
                activeReceipt.receiptId(),
                activeReceipt.grantId(),
                activeReceipt.tenantId(),
                activeReceipt.version(),
                ReceiptStatus.REVOKED,
                activeReceipt.language(),
                activeReceipt.jurisdiction(),
                activeReceipt.collectionMethod(),
                activeReceipt.consentTimestamp(),
                activeReceipt.issuedAt(),
                activeReceipt.expiresAt(),
                activeReceipt.revokedAt(),
                activeReceipt.piiPrincipal(),
                activeReceipt.piiControllers(),
                activeReceipt.services(),
                activeReceipt.safeguard(),
                activeReceipt.sensitivePiiCategoriesIncluded(),
                activeReceipt.privacyNoticeUri(),
                activeReceipt.jws());
        assertThat(receiptSigningService.verify(tamperedReceipt)).isFalse();

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());

        MvcResult revokedReceiptResult = mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipt")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"v2\""))
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.revokedAt").isNotEmpty())
                .andReturn();

        ConsentReceipt revokedReceipt = objectMapper.readValue(
                revokedReceiptResult.getResponse().getContentAsString(),
                ConsentReceipt.class);
        assertThat(revokedReceipt.receiptId()).isNotEqualTo(activeReceipt.receiptId());
        assertThat(receiptSigningService.verify(revokedReceipt)).isTrue();

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipts")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$[0].version").value(1))
                .andExpect(jsonPath("$[1].status").value("REVOKED"))
                .andExpect(jsonPath("$[1].version").value(2));
    }
}

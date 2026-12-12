package com.evpnc.consent.registry.guest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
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

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:guest_afir_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class GuestAfirAdHocIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private GrantRepository grantRepository;

    @Test
    void evJ3GuestAdHocQuotePreauthCaptureAndDeclinedGuardrails() throws Exception {
        String tenant = "tenant-guest-afir-" + UUID.randomUUID().toString().substring(0, 8);
        String evseUid = "TR*CPO*E1";
        String traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01";

        // 1. EVSE publishes ad-hoc AFIR tariff (12.00 TRY/kWh)
        mockMvc.perform(put("/v1/guest/evses/{evseUid}/channel", evseUid)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"unitPricePerKwh":12.00,"currency":"TRY","sessionFee":0.00,"vatIncluded":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitPricePerKwh").value(12.00))
                .andExpect(jsonPath("$.currency").value("TRY"))
                .andExpect(jsonPath("$.legalBasis").value("AFIR_AD_HOC_STATUTORY"))
                .andExpect(jsonPath("$.accountRequired").value(false))
                .andExpect(jsonPath("$.consentRequired").value(false));

        mockMvc.perform(get("/v1/guest/evses/{evseUid}/channel", evseUid)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitPricePerKwh").value(12.00));

        // 2. Quote transparent AFIR price (300.00 TRY max)
        MvcResult quoteRes = mockMvc.perform(post("/v1/guest/quotes")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "quote-" + UUID.randomUUID())
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"evseUid":"TR*CPO*E1","requestedMaxAmount":300.00}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.unitPricePerKwh").value(12.00))
                .andExpect(jsonPath("$.consentBundlingProhibited").value(true))
                .andReturn();
        String quoteId = objectMapper.readTree(quoteRes.getResponse().getContentAsString()).get("quoteId").asText();

        // 3. Reject bundled consent or forced signup (fail closed 400)
        mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "coerced-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quoteId":"%s","paymentMethod":"CARD_PRESENT",
                                "amount":300.00,"marketingConsentRequested":true}
                                """.formatted(quoteId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONSENT_BUNDLING_FORBIDDEN"));

        // 4. Declined guest card returns 402 and starts zero session
        mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "decline-" + UUID.randomUUID())
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quoteId":"%s","paymentMethod":"CARD_PRESENT","amount":300.00,"simulateDecline":true}
                                """.formatted(quoteId)))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"));

        // 5. Approved card pre-auth (300.00 TRY) -> CDR capture (20.0 kWh = 240.00 TRY) + idempotent replay
        String preauthKey = "preauth-" + UUID.randomUUID();
        MvcResult authRes = mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", preauthKey)
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quoteId":"%s","paymentMethod":"CARD_PRESENT","amount":300.00}
                                """.formatted(quoteId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.accountRequired").value(false))
                .andReturn();
        JsonNode authNode = objectMapper.readTree(authRes.getResponse().getContentAsString());
        String preauthId = authNode.get("preauthId").asText();

        String capKey = "cap-" + UUID.randomUUID();
        mockMvc.perform(post("/v1/guest/preauthorizations/{id}/capture", preauthId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenant)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .header("Idempotency-Key", capKey)
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"deliveredKwh":20.0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.capturedAmount").value(240.00));

        // Outbox emits CloudEvent with traceparent and zero consent grants are created for guest ad-hoc charge
        List<OutboxEvent> events = outboxRepository.findEvents(
                tenant, null, "ev.consent.guest-adhoc-changed.v1", null, null, null, 20);
        assertThat(events).extracting(OutboxEvent::eventType).contains("GuestPreauthAuthorized", "GuestChargeCaptured");
        assertThat(events).allSatisfy(e -> assertThat(e.traceparent()).isEqualTo(traceparent));
        assertThat(grantRepository.findByTenant(TenantId.of(tenant))).isEmpty();
    }

    @Test
    void enforcesGuestAfirRbacIdempotencyReplayConflictsAndCrossTenantIsolation() throws Exception {
        String tenantA = "tenant-guest-iso-a-" + UUID.randomUUID().toString().substring(0, 8);
        String tenantB = "tenant-guest-iso-b-" + UUID.randomUUID().toString().substring(0, 8);
        String evseUid = "TR*CPO*E2";

        // DRIVER cannot publish EVSE ad-hoc tariff
        mockMvc.perform(put("/v1/guest/evses/{evseUid}/channel", evseUid)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "drv_guest")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"unitPricePerKwh":10.50,"currency":"TRY","sessionFee":0.00,"vatIncluded":true}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        // Publish channel on tenantA; unknown EVSE or cross-tenant lookup returns 404
        mockMvc.perform(put("/v1/guest/evses/{evseUid}/channel", evseUid)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"unitPricePerKwh":10.50,"currency":"TRY","sessionFee":0.00,"vatIncluded":true}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(get("/v1/guest/evses/{evseUid}/channel", evseUid)
                        .header("X-Tenant-Id", tenantB)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantB)
                        .header("X-Principal-Role", "DRIVER"))
                .andExpect(status().isNotFound());

        // Idempotent quote replay + 409 conflict on modified payload
        String quoteKey = "q-idem-" + UUID.randomUUID();
        String quoteBody = """
                {"evseUid":"TR*CPO*E2","requestedMaxAmount":250.00}
                """;
        MvcResult firstQuote = mockMvc.perform(post("/v1/guest/quotes")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", quoteKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quoteBody))
                .andExpect(status().isCreated())
                .andReturn();
        MvcResult replayQuote = mockMvc.perform(post("/v1/guest/quotes")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", quoteKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quoteBody))
                .andExpect(status().isCreated())
                .andReturn();
        String expectedQuoteId = objectMapper
                .readTree(firstQuote.getResponse().getContentAsString())
                .get("quoteId").asText();
        assertThat(objectMapper.readTree(replayQuote.getResponse().getContentAsString()).get("quoteId").asText())
                .isEqualTo(expectedQuoteId);

        mockMvc.perform(post("/v1/guest/quotes")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", quoteKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"evseUid":"TR*CPO*E2","requestedMaxAmount":350.00}
                                """))
                .andExpect(status().isConflict());

        // Forced account signup & invalid traceparent & QR_WEB_PAY capture exceeding preauth guardrails
        String qId2 = objectMapper.readTree(firstQuote.getResponse().getContentAsString()).get("quoteId").asText();
        mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "signup-fail-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quoteId":"%s","paymentMethod":"QR_WEB_PAY","amount":100.00,"accountSignupForced":true}
                                """.formatted(qId2)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONSENT_BUNDLING_FORBIDDEN"));

        mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "bad-tp-" + UUID.randomUUID())
                        .header("traceparent", "00-00000000000000000000000000000000-1111111111111111-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"quoteId":"%s","paymentMethod":"QR_WEB_PAY","amount":100.00}
                                """.formatted(qId2)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TRACEPARENT"));

        String qrKey = "qr-preauth-" + UUID.randomUUID();
        String qrBody = """
                {"quoteId":"%s","paymentMethod":"QR_WEB_PAY","amount":50.00}
                """.formatted(qId2);
        MvcResult qrRes = mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", qrKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(qrBody))
                .andExpect(status().isCreated())
                .andReturn();
        mockMvc.perform(post("/v1/guest/preauthorizations")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", qrKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(qrBody))
                .andExpect(status().isCreated());
        String preId2 = objectMapper.readTree(qrRes.getResponse().getContentAsString()).get("preauthId").asText();

        mockMvc.perform(post("/v1/guest/preauthorizations/{id}/capture", preId2)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "guest-terminal")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("Idempotency-Key", "drv-cap-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"deliveredKwh":1.0}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/v1/guest/preauthorizations/{id}/capture", preId2)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .header("Idempotency-Key", "over-cap-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"deliveredKwh":10.0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAPTURE_EXCEEDS_PREAUTH"));

        String capIdem2 = "ok-cap-" + UUID.randomUUID();
        mockMvc.perform(post("/v1/guest/preauthorizations/{id}/capture", preId2)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .header("Idempotency-Key", capIdem2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"deliveredKwh":4.0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capturedAmount").value(42.00));
        mockMvc.perform(post("/v1/guest/preauthorizations/{id}/capture", preId2)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Id", "cpo-ops-01")
                        .header("X-Principal-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .header("Idempotency-Key", capIdem2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"deliveredKwh":4.0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capturedAmount").value(42.00));
    }
}

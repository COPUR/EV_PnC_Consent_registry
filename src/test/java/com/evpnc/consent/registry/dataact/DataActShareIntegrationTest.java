package com.evpnc.consent.registry.dataact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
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

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:data_act_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class DataActShareIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private JdbcDataActShareRepository dataActRepository;

    @Test
    void enforcesOpenApiContractConsentHumanConfirmationIdorAccessAuditAndRevocation() throws Exception {
        String openapi = Files.readString(Path.of("openapi/ev-data-act-sharing-v1.yaml"));
        String asyncapi = Files.readString(Path.of("asyncapi/ev-data-act-events-v1.yaml"));
        assertThat(openapi).contains(
                "openapi: 3.1.0", "/v1/data-act/shares:", "/v1/data-act/shares/{shareId}/confirm:");
        assertThat(asyncapi).contains("asyncapi: 3.0.0", "ev.consent.data-act-share-changed.v1");

        String tenant = "tr-da-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_da_01";
        registerSafeguard(tenant, "hubject");
        UUID grantId = createDataActGrant(tenant, driver, "hubject");
        UUID mandateId = UUID.randomUUID();
        String traceparent = "00-22222222222222222222222222222222-3333333333333333-01";

        // 1. Raw PII category fails closed (400)
        String piiPayload = sharePayload(driver, "veh_da_01", "fleet-analytics-eu", "hubject",
                List.of("VIN", "CHARGING_SESSION_DATA"), mandateId);
        mockMvc.perform(post("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-da-pii")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(piiPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RAW_PII_FORBIDDEN"));

        // 2. Valid create starts in PENDING_CONFIRMATION (never auto-active without human confirm)
        String createPayload = sharePayload(driver, "veh_da_01", "fleet-analytics-eu", "hubject",
                List.of("VEHICLE_TELEMETRY_SUMMARY", "CHARGING_SESSION_DATA"), mandateId);
        MvcResult created = mockMvc.perform(post("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-da-1")
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_CONFIRMATION"))
                .andExpect(jsonPath("$.humanConfirmed").value(false))
                .andExpect(jsonPath("$.grantId").value(grantId.toString()))
                .andReturn();
        String shareId = objectMapper.readTree(created.getResponse().getContentAsString()).get("shareId").asString();

        // Idempotent replay + 409 conflict
        mockMvc.perform(post("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-da-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareId").value(shareId));
        mockMvc.perform(post("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-da-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sharePayload(driver, "veh_da_01", "other-recipient", "hubject",
                                List.of("CHARGING_SESSION_DATA"), mandateId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));

        // 3. Unconfirmed share denies data access (403)
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-unconf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accessPayload("fleet-analytics-eu", List.of("CHARGING_SESSION_DATA"), mandateId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HUMAN_CONFIRMATION_REQUIRED"));

        // 4. Non-human EMSP_SERVICE and cross-driver cannot confirm share
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/confirm")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-conf-svc")
                        .header("X-Principal-Role", "EMSP_SERVICE")
                        .header("X-Principal-Id", "svc-agent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmationChannel\":\"AGENT_AUTO\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HUMAN_CONFIRMATION_REQUIRED"));
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/confirm")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-conf-idor")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        // 5. Genuine human DRIVER confirmation activates share (+ same-key idempotent replay)
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/confirm")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-conf-driver")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver)
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmationChannel\":\"DRIVER_APP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.humanConfirmed").value(true))
                .andExpect(jsonPath("$.confirmedBy").value(driver));
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/confirm")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-conf-driver")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmationChannel\":\"DRIVER_APP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // 6. Wrong recipient denied (403); wrong mandate denied; authorized access + replay
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-wrong-rec")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accessPayload("rogue-third-party", List.of("CHARGING_SESSION_DATA"), mandateId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DATA_ACT_RECIPIENT_FORBIDDEN"));
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-wrong-mnd")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accessPayload(
                                "fleet-analytics-eu", List.of("CHARGING_SESSION_DATA"), UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_MISMATCH"));

        String accBody = accessPayload("fleet-analytics-eu", List.of("CHARGING_SESSION_DATA"), mandateId);
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-ok")
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareId").value(shareId))
                .andExpect(jsonPath("$.vehicleRef").exists())
                .andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.traceparent").value(traceparent))
                .andExpect(jsonPath("$.payload.pseudonymousVehicleRef").exists());
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true));

        // 7. IDOR GET + listShares + Revocation fails closed even on SAME Idempotency-Key
        mockMvc.perform(get("/v1/data-act/shares").header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER").header("X-Principal-Id", driver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get("/v1/data-act/shares/" + shareId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("traceparent", traceparent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"driver_revoked_share\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mockMvc.perform(post("/v1/data-act/shares/" + shareId + "/access")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-acc-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DATA_ACT_SHARE_REVOKED"));

        // 8. Verify Data Act access log & CloudEvents outbox events (traceparent, mandateid, vehicleRef)
        assertThat(dataActRepository.findAccessLogsByTenant(
                com.evpnc.consent.registry.tenancy.TenantId.of(tenant))).isNotEmpty();
        List<OutboxEvent> events = outboxRepository.findEvents(tenant,
                List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.data-act-share-changed.v1", List.of(), null, driver, 20);
        assertThat(events.stream().map(OutboxEvent::eventType).toList())
                .contains("DataActShareRequested", "DataActShareActivated",
                        "DataActShareAccessed", "DataActShareRevoked");
        JsonNode headers = objectMapper.readTree(events.getFirst().headersJson());
        JsonNode evPayload = objectMapper.readTree(events.getFirst().payloadJson());
        assertThat(headers.get("traceparent").asString()).isEqualTo(traceparent);
        assertThat(headers.get("mandateid").asString()).startsWith("mnd-");
        assertThat(evPayload.get("vehicleRef").asString()).startsWith("vref-");

        // 9. Underlying grant revocation blocks active share access
        MvcResult s2 = mockMvc.perform(post("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-da-2")
                        .contentType(MediaType.APPLICATION_JSON).content(createPayload))
                .andExpect(status().isCreated()).andReturn();
        String share2 = objectMapper.readTree(s2.getResponse().getContentAsString()).get("shareId").asString();
        mockMvc.perform(post("/v1/data-act/shares/" + share2 + "/confirm")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-conf-2")
                        .header("X-Principal-Role", "DRIVER").header("X-Principal-Id", driver)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-grt-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/v1/data-act/shares/" + share2 + "/access")
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", "idem-acc-s2")
                        .contentType(MediaType.APPLICATION_JSON).content(accBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CONSENT_NOT_ACTIVE"));
    }

    private String sharePayload(String driver, String vehicleId, String recipientId, String hubId,
            List<String> categories, UUID mandateId) {
        return objectMapper.writeValueAsString(Map.of(
                "driverRef", driver,
                "vehicleId", vehicleId,
                "recipientId", recipientId,
                "recipientName", "EU Fleet Analytics GmbH",
                "hubId", hubId,
                "purposeCode", "DATA_ACT_VEHICLE_CHARGING_SHARE",
                "dataCategories", categories,
                "mandateId", mandateId.toString(),
                "expiresAt", Instant.now().plusSeconds(3600).toString()));
    }

    private String accessPayload(String recipientId, List<String> categories, UUID mandateId) {
        return objectMapper.writeValueAsString(Map.of(
                "recipientId", recipientId,
                "requestedCategories", categories,
                "mandateId", mandateId.toString()));
    }

    private void registerSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of("hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(), "contractReference", "SCC-" + hubId,
                "status", SafeguardStatus.ACTIVE.name(), "signedAt", now.minusSeconds(3600).toString(),
                "kvkkNotifiedAt", now.minusSeconds(1800).toString(), "effectiveFrom", now.minusSeconds(3600).toString(),
                "expiresAt", now.plusSeconds(86400).toString()));
        mockMvc.perform(post("/api/v1/safeguards").header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated());
    }

    private UUID createDataActGrant(String tenant, String driver, String hubId) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/grants").header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-da-grt-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driver, "hubId", hubId,
                                "purposeCode", "DATA_ACT_VEHICLE_CHARGING_SHARE"))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("grantId").asString());
    }
}

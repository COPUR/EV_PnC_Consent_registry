package com.evpnc.consent.registry.mandate;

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
        "spring.datasource.url=jdbc:h2:mem:mandate_mcp_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class McpMandateIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private JdbcMandateRepository mandateRepository;

    @Test
    void enforcesOpenApiContractConsentSpendCapsDryRunIdempotencyRevokeAndKillSwitch() throws Exception {
        String spec = Files.readString(Path.of("openapi/ev-mandate-mcp-v1.yaml"));
        assertThat(spec).contains("openapi: 3.1.0", "/v1/mandates:", "/v1/mcp/tools/{toolName}/invoke:");

        String tenant = "tr-mcp-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_mcp_01";
        registerSafeguard(tenant, "hubject");
        UUID grantId = createGrant(tenant, driver, "hubject");

        mockMvc.perform(get("/v1/mcp/tools").header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("ev.charging.preauthorize"))
                .andExpect(jsonPath("$[0].supportsDryRun").value(true));

        String mandatePayload = objectMapper.writeValueAsString(Map.of(
                "agentId", "agent-mcp-01",
                "driverRef", driver,
                "vehicleId", "veh_tr_001",
                "scopes", List.of("ev.charging.preauthorize", "ev.consent.evaluate"),
                "perTxCapMinor", 5000,
                "dailyCapMinor", 8000,
                "monthlyCapMinor", 20000,
                "currency", "TRY",
                "allowedCounterparties", List.of("hubject"),
                "expiresAt", Instant.now().plusSeconds(3600).toString()));

        MvcResult created = mockMvc.perform(post("/v1/mandates")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-mnd-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mandatePayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();
        String mandateId = objectMapper.readTree(
                created.getResponse().getContentAsString()).get("mandateId").asString();

        mockMvc.perform(get("/v1/mandates/" + mandateId).header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vehicleId").value("veh_tr_001"));

        // IDOR check: another DRIVER principal cannot read or invoke
        mockMvc.perform(get("/v1/mandates/" + mandateId)
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-idor-inv")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 100L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(post("/v1/mandates")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-mnd-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mandatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mandateId").value(mandateId));

        // Conflicting scopes on same Idempotency-Key returns 409 CONFLICT
        String widenedPayload = objectMapper.writeValueAsString(Map.of(
                "agentId", "agent-mcp-01", "driverRef", driver, "vehicleId", "veh_tr_001",
                "scopes", List.of("ev.charging.preauthorize", "ev.rights.submit"),
                "perTxCapMinor", 5000, "dailyCapMinor", 8000, "monthlyCapMinor", 20000,
                "currency", "TRY", "allowedCounterparties", List.of("hubject"),
                "expiresAt", Instant.now().plusSeconds(3600).toString()));
        mockMvc.perform(post("/v1/mandates")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-mnd-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(widenedPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));

        // Missing required fields yield 400 BAD_REQUEST (not 500 NPE)
        mockMvc.perform(post("/v1/agents/agent-mcp-01/kill-switch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KILL_SWITCH_ENABLED_MISSING"));
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-bad-purpose")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mandateId\":\"" + mandateId + "\",\"counterpartyId\":\"hubject\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PURPOSE_CODE_MISSING"));

        // 1. Fail-closed on unconsented counterparty
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-bad-cp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "gireve", 1000L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_COUNTERPARTY_FORBIDDEN"));

        // 2. Dry-run checks policy/caps without deducting balance
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-dry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 4000L, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DRY_RUN"))
                .andExpect(jsonPath("$.chargedMinor").value(0))
                .andExpect(jsonPath("$.remainingDailyMinor").value(8000));

        // 3. Real invocation charges 4000 and replays idempotently without double charge
        String chargeBody = invokeBody(mandateId, "hubject", 4000L, false);
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-1")
                        .header("traceparent", "00-11111111111111111111111111111111-2222222222222222-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chargeBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMITTED"))
                .andExpect(jsonPath("$.consentId").value(grantId.toString()))
                .andExpect(jsonPath("$.remainingDailyMinor").value(4000));

        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chargeBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.remainingDailyMinor").value(4000));

        // IDOR replay check: another DRIVER supplying victim's Idempotency-Key & payload still gets 403
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-1")
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chargeBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        // 4. Exceeding per-tx cap and daily cap fails closed (403)
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-pertx")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 5500L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_PER_TX_CAP_EXCEEDED"));

        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-cap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 4500L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_DAILY_CAP_EXCEEDED"));

        mockMvc.perform(post("/v1/mcp/tools/ev.rights.submit/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-scope")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 0L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_SCOPE_FORBIDDEN"));

        // 5. Immediate revocation blocks further invocations
        mockMvc.perform(post("/v1/mandates/" + mandateId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Driver stopped agent\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-after-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandateId, "hubject", 1000L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_NOT_ACTIVE"));

        // 6. Agent kill switch requires ADMIN/DPO role and blocks all mandates for that agent
        mockMvc.perform(post("/v1/agents/agent-mcp-01/kill-switch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"reason\":\"Unauthorized\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("KILL_SWITCH_ROLE_FORBIDDEN"));

        mockMvc.perform(post("/v1/agents/agent-mcp-01/kill-switch")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"reason\":\"Anomaly detected\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        MvcResult m2 = mockMvc.perform(post("/v1/mandates")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-mnd-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mandatePayload))
                .andExpect(status().isCreated()).andReturn();
        String mandate2 = objectMapper.readTree(m2.getResponse().getContentAsString()).get("mandateId").asString();
        mockMvc.perform(post("/v1/mcp/tools/ev.charging.preauthorize/invoke")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-inv-ks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invokeBody(mandate2, "hubject", 100L, false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AGENT_KILL_SWITCH_ACTIVE"));

        List<OutboxEvent> events = outboxRepository.findEvents(tenant,
                List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.decision-logged.v1", List.of(), null, driver, 20);
        assertThat(events).isNotEmpty();
        OutboxEvent permittedEvent = events.stream()
                .filter(e -> "McpToolInvoked".equals(e.eventType())).findFirst().orElseThrow();
        JsonNode headers = objectMapper.readTree(permittedEvent.headersJson());
        JsonNode payload = objectMapper.readTree(permittedEvent.payloadJson());
        assertThat(headers.get("mandateid").asString()).startsWith("mnd-");
        assertThat(headers.get("traceparent").asString())
                .isEqualTo("00-11111111111111111111111111111111-2222222222222222-01");
        assertThat(payload.get("agent.id").asString()).isEqualTo("agent-mcp-01");
        assertThat(payload.get("mandate.id").asString()).isEqualTo(mandateId);
        assertThat(payload.get("consent.id").asString()).isEqualTo(grantId.toString());
        assertThat(events.stream().filter(e -> "McpToolDenied".equals(e.eventType())).count())
                .isGreaterThanOrEqualTo(5L);
        assertThat(mandateRepository.findAuditByTenant(com.evpnc.consent.registry.tenancy.TenantId.of(tenant)))
                .anyMatch(a -> a.outcome() == McpToolDecisionOutcome.DENIED);
    }

    private String invokeBody(String mandateId, String counterpartyId, long amountMinor, boolean dryRun) {
        return objectMapper.writeValueAsString(Map.of(
                "mandateId", mandateId,
                "counterpartyId", counterpartyId,
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "amountMinor", amountMinor,
                "dryRun", dryRun));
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

    private UUID createGrant(String tenant, String driver, String hubId) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/grants").header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "idem-grt-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driver, "hubId", hubId, "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("grantId").asString());
    }
}

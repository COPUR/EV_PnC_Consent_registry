package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.shared.RegistryExceptionHandler;
import com.evpnc.consent.registry.tenancy.InMemoryTenantRepository;
import com.evpnc.consent.registry.tenancy.TenantProperties;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class OutboxControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void stagesGrantAndPropagationOutboxEventsEnforcesDriverAuthAndSupportsRelayControls() throws Exception {
        String t = "outbox-it-" + UUID.randomUUID().toString().substring(0, 8);
        String other = "outbox-other-" + UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        mockMvc.perform(post("/api/v1/safeguards").header("X-Tenant-Id", t).header("X-Principal-Role", "DPO")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                        "hubId", "hubject", "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                        "contractReference", "SCC-OUTBOX-hubject", "status", SafeguardStatus.ACTIVE.name(),
                        "signedAt", now.minusSeconds(3600).toString(), "kvkkNotifiedAt", now.minusSeconds(1800)
                                .toString(), "effectiveFrom", now.minusSeconds(3600).toString(),
                        "expiresAt", now.plusSeconds(86400).toString())))).andExpect(status().isCreated());
        MvcResult cr = postJson(mockMvc, "/v1/grants", t, objectMapper.writeValueAsString(Map.of("driverRef",
                "drv_outbox_it_01", "hubId", "hubject", "purposeCode", "ROAMING_TOKEN_SYNC")))
                .andExpect(status().isCreated()).andReturn();
        String gid = String.valueOf(objectMapper.readValue(cr.getResponse().getContentAsString(), Map.class)
                .get("grantId"));

        mockMvc.perform(post("/v1/grants/" + gid + "/revoke").header("X-Tenant-Id", t)
                .header("X-Correlation-Id", "corr-outbox-it-1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVOKED"));
        postJson(mockMvc, "/v1/propagation/dispatch", t, "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.deliveredCount").value(1));
        getReq(mockMvc, "/v1/outbox/status?driverRef=drv_outbox_it_01", t).andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("registry"))
                .andExpect(jsonPath("$.pendingCount").value(5)).andExpect(jsonPath("$.unpublishedCount").value(5));
        MvcResult ev = getReq(mockMvc,
                "/api/v1/outbox/events?status=PENDING,IN_FLIGHT,FAILED_RETRYABLE&driverRef=drv_outbox_it_01", t)
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].eventType").value("RoamingGrantActive"))
                .andExpect(jsonPath("$[1].eventType").value("GrantCreated"))
                .andExpect(jsonPath("$[2].eventType").value("RoamingGrantRevoked"))
                .andExpect(jsonPath("$[3].eventType").value("GrantRevoked"))
                .andExpect(jsonPath("$[4].topic").value("ev.consent.revocation-propagation.v1")).andReturn();
        assertThat(objectMapper.readValue(ev.getResponse().getContentAsString(), List.class)).hasSize(5);
        getReq(mockMvc, "/v1/outbox/events?topic=ev.consent.safeguard-changed.v1", t)
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].eventType").value("SafeguardRegistered"));
        getReq(mockMvc, "/v1/outbox/events?driverRef=drv_outbox_it_01", other)
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/v1/outbox/events").header("X-Tenant-Id", t).header("X-Principal-Role", "DRIVER")
                .header("X-Principal-Id", "drv_outbox_it_01")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));
        mockMvc.perform(post("/v1/outbox/relay/pause").header("X-Tenant-Id", t).header("X-Principal-Role", "DRIVER")
                .header("X-Principal-Id", "drv_outbox_it_01")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));
        getReq(mockMvc, "/v1/outbox/events?status=BOGUS", t).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OUTBOX_STATUS"));
        getReq(mockMvc, "/v1/outbox/events?limit=0", t).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
        postJson(mockMvc, "/v1/outbox/relay/pause", t, null).andExpect(jsonPath("$.relayState").value("PAUSED"));
        postJson(mockMvc, "/v1/outbox/relay/flush", t, "{\"maxEvents\":0}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MAX_EVENTS"));
        postJson(mockMvc, "/v1/outbox/relay/run-once", t, "{\"maxEvents\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.failedCount").value(1));
        postJson(mockMvc, "/v1/outbox/relay/resume", t, null).andExpect(jsonPath("$.relayState").value("RUNNING"));
    }

    @Test void drainsAndRestartsOutboxCleanlyThroughControllerWithPublisher() throws Exception {
        Clock clk = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);
        InMemoryOutboxRepository repo = new InMemoryOutboxRepository(clk);
        AtomicLong offsets = new AtomicLong();
        OutboxPublisher okPub = new OutboxPublisher() {
            @Override public PublishReceipt publish(OutboxEvent e) {
                return new PublishReceipt(0, offsets.getAndIncrement());
            }
            @Override public Optional<PublishReceipt> findPublishedEvent(String t, String k, UUID eid) {
                return Optional.empty();
            }
            @Override public void resetSession() { }
        };
        OutboxRelayService relay = new OutboxRelayService(repo, okPub, clk, List.of("consent-registry"),
                false, 500L, 20, 10, 500L, 5000L, "standalone-worker");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new OutboxController(relay, new TenantRequestResolver(
                new TenantScopeService(new InMemoryTenantRepository(), new TenantProperties(), clk))))
                .setControllerAdvice(new RegistryExceptionHandler(clk)).build();
        repo.insertIdempotent(
                OutboxTestFixtures.grantEvent("t-ctl", UUID.randomUUID(), 2, "drv_ctl_1", 0, clk.instant()));
        repo.insertIdempotent(
                OutboxTestFixtures.grantEvent("t-ctl", UUID.randomUUID(), 2, "drv_ctl_2", 0, clk.instant()));
        postJson(mvc, "/v1/outbox/relay/pause", "t-ctl", null).andExpect(jsonPath("$.relayState").value("PAUSED"));
        postJson(mvc, "/v1/outbox/relay/flush", "t-ctl", "{\"maxEvents\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.claimedCount").value(1))
                .andExpect(jsonPath("$.publishedCount").value(1)).andExpect(jsonPath("$.unpublishedCount").value(1));
        postJson(mvc, "/v1/outbox/relay/restart", "t-ctl", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.relayState").value("RUNNING"))
                .andExpect(jsonPath("$.generation").value(2)).andExpect(jsonPath("$.publishedCount").value(1))
                .andExpect(jsonPath("$.unpublishedCount").value(0));
    }
    private static ResultActions getReq(MockMvc mvc, String uri, String t) throws Exception {
        return mvc.perform(get(uri).header("X-Tenant-Id", t));
    }
    private static ResultActions postJson(MockMvc mvc, String uri, String tenant, String body) throws Exception {
        var req = post(uri).header("X-Tenant-Id", tenant);
        if (body != null) { req.contentType(MediaType.APPLICATION_JSON).content(body); }
        return mvc.perform(req);
    }
}

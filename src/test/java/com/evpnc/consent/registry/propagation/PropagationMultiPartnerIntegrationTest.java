package com.evpnc.consent.registry.propagation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.JsonNode;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "CON_BOOTSTRAP_TENANT_ID=tr-evpnc-emsp-01",
        "CON_ROAMING_PARTNERS=hubject,gireve",
        "CON_REVOCATION_SLA_SECONDS=1",
        "CON_PROPAGATION_MAX_ATTEMPTS=3",
        "CON_PROPAGATION_DISPATCHER_MODE=http",
        "CON_PARTNER_HTTP_ENABLED=true"
})
@AutoConfigureMockMvc
class PropagationMultiPartnerIntegrationTest {

    private static HttpServer partnerServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void registerPartnerWebhooks(DynamicPropertyRegistry registry) throws IOException {
        if (partnerServer == null) {
            partnerServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            partnerServer.createContext("/v1/partner-webhooks/hubject/revocations", exchange -> {
                byte[] resp = "{\"ackReference\":\"dryrun-hubject-it\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(202, resp.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp);
                }
            });
            partnerServer.createContext("/v1/partner-webhooks/gireve/revocations", exchange -> {
                byte[] resp = "{\"code\":\"PARTNER_NOT_ALLOWLISTED\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(503, resp.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp);
                }
            });
            partnerServer.start();
        }
        int port = partnerServer.getAddress().getPort();
        registry.add("CON_PARTNER_WEBHOOK_URLS", () ->
                "hubject=http://127.0.0.1:" + port + "/v1/partner-webhooks/hubject/revocations,"
                        + "gireve=http://127.0.0.1:" + port + "/v1/partner-webhooks/gireve/revocations");
    }

    @AfterAll
    static void stopPartnerServer() {
        if (partnerServer != null) {
            partnerServer.stop(0);
            partnerServer = null;
        }
    }

    @Test
    void fanOutSiblingDeduplicationAndSlaEscalationOverV1PropagationEndpoints() throws Exception {
        String tenant = "tr-evpnc-emsp-01";
        String hubjectGrantId = createGrant(tenant, "drv_evj2_it", "hubject");
        String gireveGrantId = createGrant(tenant, "drv_evj2_it", "gireve");
        String correlationId = "corr-evj2-it-01";

        mockMvc.perform(post("/v1/grants/" + hubjectGrantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Correlation-Id", correlationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/v1/grants/" + gireveGrantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Correlation-Id", correlationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/v1/propagation/tasks?status=PENDING")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        MvcResult firstDispatch = mockMvc.perform(post("/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(2))
                .andExpect(jsonPath("$.deliveredCount").value(1))
                .andExpect(jsonPath("$.retryableFailureCount").value(1))
                .andExpect(jsonPath("$.escalatedCount").value(0))
                .andReturn();

        JsonNode firstTasks = objectMapper.readTree(firstDispatch.getResponse().getContentAsString()).get("tasks");
        assertThat(findByHub(firstTasks, "hubject").get("status").asString()).isEqualTo("DELIVERED");
        assertThat(findByHub(firstTasks, "gireve").get("status").asString()).isEqualTo("FAILED_RETRYABLE");

        Thread.sleep(1150L);

        MvcResult secondDispatch = mockMvc.perform(post("/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(1))
                .andExpect(jsonPath("$.escalatedCount").value(1))
                .andReturn();

        JsonNode gireveEscalated = objectMapper.readTree(secondDispatch.getResponse().getContentAsString())
                .get("tasks").get(0);
        assertThat(gireveEscalated.get("hubId").asString()).isEqualTo("gireve");
        assertThat(gireveEscalated.get("status").asString()).isEqualTo("ESCALATED");
        assertThat(gireveEscalated.get("escalated").asBoolean()).isTrue();
        assertThat(gireveEscalated.get("escalationReason").asString()).isEqualTo("REVOCATION_SLA_BREACHED");
        assertThat(gireveEscalated.get("slaBreached").asBoolean()).isTrue();
        assertThat(gireveEscalated.get("attemptCount").asInt()).isEqualTo(2);
    }

    private String createGrant(String tenant, String driverRef, String hubId) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "driverRef", driverRef,
                "hubId", hubId,
                "purposeCode", "CHARGING-AUTHORISATION",
                "dataCategories", Set.of("TOKEN_UID", "EMAID"),
                "noticeVersion", "v1",
                "noticeContentHash", "sha256-evj1"));
        MvcResult res = mockMvc.perform(post("/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("grantId").asString();
    }

    private static JsonNode findByHub(JsonNode tasks, String hubId) {
        for (JsonNode task : tasks) {
            if (hubId.equals(task.get("hubId").asString())) {
                return task;
            }
        }
        throw new AssertionError("Missing task for hub " + hubId);
    }
}

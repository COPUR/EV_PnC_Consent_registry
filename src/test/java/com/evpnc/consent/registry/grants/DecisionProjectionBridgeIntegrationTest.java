package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"CON_BOOTSTRAP_TENANT_ID=tr-evpnc-emsp-01"})
@AutoConfigureMockMvc
class DecisionProjectionBridgeIntegrationTest {

    private static HttpServer decisionServer;
    private static volatile int stubStatus = 202;
    private static final List<RecordedRequest> RECORDED = new CopyOnWriteArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void registerDecisionProperties(DynamicPropertyRegistry registry) throws IOException {
        if (decisionServer == null) {
            decisionServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            decisionServer.createContext("/v1/projections/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                RECORDED.add(new RecordedRequest(ex.getRequestURI().getPath(),
                        ex.getRequestHeaders().getFirst("X-Tenant-Id"),
                        ex.getRequestHeaders().getFirst("Authorization"), body));
                byte[] resp = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(stubStatus, stubStatus < 300 ? resp.length : 0);
                try (OutputStream os = ex.getResponseBody()) {
                    if (stubStatus < 300) {
                        os.write(resp);
                    }
                }
            });
            decisionServer.start();
        }
        registry.add("DECISION_SERVICE_URL", () -> "http://127.0.0.1:" + decisionServer.getAddress().getPort());
    }

    @AfterAll
    static void stopServer() {
        if (decisionServer != null) {
            decisionServer.stop(0);
            decisionServer = null;
        }
    }

    @BeforeEach
    void resetStub() {
        stubStatus = 202;
        RECORDED.clear();
    }

    @Test
    void createsGrantPublishesProjectionsFetchesReceiptAndRevokesViaV1Routes() throws Exception {
        String grantBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_evj1_001", "hubId", "hubject", "purposeCode", "charging-authorisation",
                "dataCategories", Set.of("emaid"), "collectionMethod", "IN_APP_EXPLICIT",
                "language", "en", "noticeVersion", "v1", "noticeContentHash", "sha256-evj1"));
        MvcResult createResult = mockMvc.perform(post("/v1/grants")
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .header("Authorization", "Bearer test-forward-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isCreated()).andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andReturn();
        assertThat(createResult.getResponse().getHeader("Location")).contains("/v1/grants/");
        String grantId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("grantId").asString();
        assertThat(RECORDED).hasSize(2);
        assertThat(RECORDED.get(0).path()).isEqualTo("/v1/projections/safeguards");
        assertThat(RECORDED.get(0).authorization()).isEqualTo("Bearer test-forward-token");
        assertThat(RECORDED.get(1).path()).isEqualTo("/v1/projections/grants");
        JsonNode active = objectMapper.readTree(RECORDED.get(1).body());
        assertThat(active.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(active.get("purposes").get(0).asString()).isEqualTo("CHARGING-AUTHORISATION");
        assertThat(active.get("dataCategories").get(0).asString()).isEqualTo("EMAID");

        mockMvc.perform(get("/v1/grants/" + grantId + "/receipt").header("X-Tenant-Id", "tr-evpnc-emsp-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.receiptId").isNotEmpty())
                .andExpect(jsonPath("$.jws.alg").value("ES256"));
        mockMvc.perform(post("/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVOKED"));
        assertThat(RECORDED).hasSize(3);
        JsonNode revokedPayload = objectMapper.readTree(RECORDED.get(2).body());
        assertThat(revokedPayload.get("status").asString()).isEqualTo("REVOKED");
        assertThat(revokedPayload.get("revokedAt").asString()).isNotBlank();
    }

    @Test
    void commitsLocalRevocationBeforeProjectionEvenWhenDecisionReturns503() throws Exception {
        String grantBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_evj2_durable_001", "hubId", "gireve", "purposeCode", "CHARGING-AUTHORISATION",
                "dataCategories", Set.of("TOKEN_UID"), "collectionMethod", "IN_APP_EXPLICIT",
                "language", "en", "noticeVersion", "v1", "noticeContentHash", "sha256-evj1"));
        MvcResult createResult = mockMvc.perform(post("/v1/grants")
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("grantId").asString();

        stubStatus = 503;
        mockMvc.perform(post("/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("DECISION_PROJECTION_FAILED"));

        mockMvc.perform(get("/v1/grants/" + grantId)
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(get("/v1/propagation/tasks?grantId=" + grantId)
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("PENDING"));

        // Retrying revocation once Decision recovers flushes the pending REVOKED projection.
        int countBeforeRetry = RECORDED.size();
        stubStatus = 202;
        mockMvc.perform(post("/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        assertThat(RECORDED).hasSize(countBeforeRetry + 1);
        JsonNode retriedPayload = objectMapper.readTree(RECORDED.getLast().body());
        assertThat(retriedPayload.get("grantId").asString()).isEqualTo(grantId);
        assertThat(retriedPayload.get("status").asString()).isEqualTo("REVOKED");
    }

    @Test
    void failsClosedWhenDecisionProjectionReturns503() throws Exception {
        stubStatus = 503;
        String grantBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", "drv_evj1_002", "hubId", "hubject", "purposeCode", "CHARGING-AUTHORISATION",
                "dataCategories", Set.of("EMAID"), "collectionMethod", "IN_APP_EXPLICIT",
                "language", "en", "noticeVersion", "v1", "noticeContentHash", "sha256-evj1"));
        mockMvc.perform(post("/v1/grants").header("X-Tenant-Id", "tr-evpnc-emsp-01")
                        .contentType(MediaType.APPLICATION_JSON).content(grantBody))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("DECISION_PROJECTION_FAILED"));
    }

    private record RecordedRequest(String path, String tenantId, String authorization, String body) {
    }
}

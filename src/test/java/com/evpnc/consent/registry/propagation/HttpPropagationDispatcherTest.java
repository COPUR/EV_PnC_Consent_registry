package com.evpnc.consent.registry.propagation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.tenancy.TenantId;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
// Uses project-configured Jackson 3 (tools.jackson.databind)
import tools.jackson.databind.JsonNode;
// Uses project-configured Jackson 3 (tools.jackson.databind)
import tools.jackson.databind.ObjectMapper;

class HttpPropagationDispatcherTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<CapturedWebhook> captured = new CopyOnWriteArrayList<>();
    private final AtomicInteger statusToReturn = new AtomicInteger(202);
    private volatile String bodyToReturn = "{\"ackReference\":\"dryrun-hubject-ack-1\"}";
    private HttpServer server;
    private HttpPropagationDispatcher dispatcher;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/partner-webhooks/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            captured.add(new CapturedWebhook(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("X-Tenant-Id"),
                    exchange.getRequestHeaders().getFirst("X-Correlation-Id"),
                    body));
            int code = statusToReturn.get();
            byte[] respBytes = bodyToReturn.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, respBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(respBytes);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        if (dispatcher != null) {
            dispatcher.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void dispatches202WithServiceBearerTokenOnlyAndNeverForwardsInboundJwt() throws Exception {
        String endpoints = "hubject=http://127.0.0.1:" + server.getAddress().getPort()
                + "/v1/partner-webhooks/hubject/revocations";
        dispatcher = new HttpPropagationDispatcher(
                objectMapper, "http", true, endpoints, 1500L, "partner-svc-token-202");

        MockHttpServletRequest inbound = new MockHttpServletRequest();
        inbound.addHeader("Authorization", "Bearer user-operator-jwt-must-not-leak");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(inbound));

        PropagationTask task = sampleTask("hubject", "corr-http-202");
        PropagationDispatcher.DispatchResult result = dispatcher.dispatch(task);

        assertThat(result.delivered()).isTrue();
        assertThat(result.ackReference()).isEqualTo("dryrun-hubject-ack-1");
        assertThat(result.errorDetail()).isNull();
        assertThat(captured).hasSize(1);
        CapturedWebhook req = captured.get(0);
        assertThat(req.authorization()).isEqualTo("Bearer partner-svc-token-202");
        assertThat(req.authorization()).doesNotContain("user-operator-jwt-must-not-leak");
        assertThat(req.tenantId()).isEqualTo("tr-evpnc-emsp-01");
        assertThat(req.correlationId()).isEqualTo("corr-http-202");
        JsonNode json = objectMapper.readTree(req.body());
        assertThat(json.get("taskId").asString()).isEqualTo(task.taskId().toString());
        assertThat(json.get("hubId").asString()).isEqualTo("hubject");
        assertThat(json.get("attemptNumber").asInt()).isEqualTo(1);

        bodyToReturn = "";
        PropagationDispatcher.DispatchResult fallbackAck = dispatcher.dispatch(task);
        assertThat(fallbackAck.delivered()).isTrue();
        assertThat(fallbackAck.ackReference()).isEqualTo("http-ack:hubject:" + task.taskId());
    }

    @Test
    void failsClosedOnHttp503FromPartnerWebhook() {
        statusToReturn.set(503);
        bodyToReturn = "{\"code\":\"PARTNER_NOT_ALLOWLISTED\",\"detail\":\"gireve blocked\"}";
        String endpoints = "gireve=http://127.0.0.1:" + server.getAddress().getPort()
                + "/v1/partner-webhooks/gireve/revocations";
        dispatcher = new HttpPropagationDispatcher(objectMapper, "http", true, endpoints, 1500L, "");

        PropagationDispatcher.DispatchResult result = dispatcher.dispatch(sampleTask("gireve", "corr-http-503"));

        assertThat(result.delivered()).isFalse();
        assertThat(result.ackReference()).isNull();
        assertThat(result.errorDetail()).contains("Partner HTTP 503").contains("PARTNER_NOT_ALLOWLISTED");
    }

    @Test
    void failsClosedOnUnreachablePortAndMissingPartnerUrl() throws IOException {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        String endpoints = "gireve=http://127.0.0.1:" + unusedPort + "/v1/partner-webhooks/gireve/revocations";
        dispatcher = new HttpPropagationDispatcher(objectMapper, "http", true, endpoints, 500L, "svc-token-abc");

        PropagationDispatcher.DispatchResult connRefused = dispatcher.dispatch(sampleTask("gireve", "corr-conn"));
        assertThat(connRefused.delivered()).isFalse();
        assertThat(connRefused.errorDetail()).startsWith("Partner HTTP error:");

        PropagationDispatcher.DispatchResult missingUrl = dispatcher.dispatch(sampleTask("eclearing", "corr-miss"));
        assertThat(missingUrl.delivered()).isFalse();
        assertThat(missingUrl.errorDetail()).contains("PARTNER_WEBHOOK_URL_MISSING").contains("eclearing");
    }

    @Test
    void delegatesToSimulatedFallbackWhenHttpDisabledOrStubModeAndSupportsServiceToken() {
        String endpoints = "hubject=http://127.0.0.1:" + server.getAddress().getPort()
                + "/v1/partner-webhooks/hubject/revocations";
        PropagationTask task = sampleTask("hubject", "corr-stub");

        try (HttpPropagationDispatcher disabledNoEndpoints =
                new HttpPropagationDispatcher(objectMapper, "http", false, "", 1500L, "")) {
            PropagationDispatcher.DispatchResult sim = disabledNoEndpoints.dispatch(task);
            assertThat(sim.delivered()).isTrue();
            assertThat(sim.ackReference()).isEqualTo("hub-ack:hubject:" + task.taskId());
        }

        try (HttpPropagationDispatcher disabledWithEndpoints =
                new HttpPropagationDispatcher(objectMapper, "http", false, endpoints, 1500L, "")) {
            PropagationDispatcher.DispatchResult blocked = disabledWithEndpoints.dispatch(task);
            assertThat(blocked.delivered()).isFalse();
            assertThat(blocked.errorDetail()).contains("PARTNER_HTTP_DISABLED");
        }
        assertThat(captured).isEmpty();

        try (HttpPropagationDispatcher stubMode =
                new HttpPropagationDispatcher(objectMapper, "stub", true, endpoints, 1500L, "")) {
            PropagationDispatcher.DispatchResult sim = stubMode.dispatch(task);
            assertThat(sim.delivered()).isTrue();
            assertThat(sim.ackReference()).isEqualTo("hub-ack:hubject:" + task.taskId());
        }
        assertThat(captured).isEmpty();

        dispatcher = new HttpPropagationDispatcher(objectMapper, "http", true, endpoints, 1500L, "svc-fallback-token");
        PropagationDispatcher.DispatchResult withFallbackToken = dispatcher.dispatch(task);
        assertThat(withFallbackToken.delivered()).isTrue();
        assertThat(captured).hasSize(1);
        assertThat(captured.get(0).authorization()).isEqualTo("Bearer svc-fallback-token");
    }

    @Test
    void rejectsInvalidTimeoutOrMalformedEndpointConfiguration() {
        assertThatThrownBy(() -> new HttpPropagationDispatcher(objectMapper, "http", true, "", 50L, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HttpPropagationDispatcher(
                objectMapper, "http", true, "hubject=ftp://invalid.local/hook", 1500L, ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static PropagationTask sampleTask(String hubId, String correlationId) {
        Instant now = Instant.parse("2026-12-06T08:00:00Z");
        return new PropagationTask(
                UUID.randomUUID(),
                TenantId.of("tr-evpnc-emsp-01"),
                UUID.randomUUID(),
                UUID.randomUUID(),
                2,
                "drv_http_test",
                hubId,
                "CHARGING-AUTHORISATION",
                "USER_WITHDREW_CONSENT",
                PropagationStatus.PENDING,
                0,
                3,
                now,
                now.plusSeconds(2),
                null,
                null,
                null,
                null,
                correlationId,
                now);
    }

    private record CapturedWebhook(
            String path,
            String authorization,
            String tenantId,
            String correlationId,
            String body) {
    }
}

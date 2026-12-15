package com.evpnc.consent.registry.safeguards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class SafeguardAlertsIntegrationTest {

    @TestConfiguration
    static class QueryCountingConfig {
        @Bean
        static AtomicInteger safeguardRepoCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor safeguardCountingProxy(AtomicInteger safeguardRepoCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName)
                        throws BeansException {
                    if (bean instanceof SafeguardRepository repo) {
                        return Proxy.newProxyInstance(
                                SafeguardRepository.class.getClassLoader(),
                                new Class<?>[] {SafeguardRepository.class},
                                (proxy, method, args) -> {
                                    safeguardRepoCallCounter.incrementAndGet();
                                    try {
                                        return method.invoke(repo, args);
                                    } catch (InvocationTargetException ex) {
                                        throw ex.getCause();
                                    }
                                });
                    }
                    return bean;
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AtomicInteger safeguardRepoCallCounter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Value("${registry.safeguard.max-queries-per-check:6}")
    private int maxQueriesPerCheck;

    @Value("${registry.safeguard.max-operation-latency-ms:500}")
    private long maxOperationLatencyMs;

    @Test
    void alertsIdentifyOverdueDueSoonAndExpiringSafeguardsAndClearAfterBoardNotification()
            throws Exception {
        String tenant = uniqueTenant("sfg-alerts");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_no_sfg_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_MISSING"));

        registerSafeguard(
                tenant,
                "hubject",
                now.minus(10, ChronoUnit.DAYS),
                now.plus(120, ChronoUnit.DAYS));

        registerSafeguard(
                tenant,
                "gireve",
                now.minus(5, ChronoUnit.DAYS),
                now.plus(10, ChronoUnit.DAYS));

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_sfg_01"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_sfg_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kvkkNotifiedAt\":\"" + now + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .queryParam("asOf", now.toString())
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvaluated").value(2))
                .andExpect(jsonPath("$.overdueCount").value(1))
                .andExpect(jsonPath("$.dueSoonCount").value(1))
                .andExpect(jsonPath("$.expiringSoonCount").value(1))
                .andExpect(jsonPath("$.expiredCount").value(0));

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .queryParam("asOf", now.toString())
                        .queryParam("limit", "1")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvaluated").value(1));

        String idemKey = "sfg-notify-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "kvkkNotifiedAt", now.toString(),
                                "boardNotificationReference", "KVKK-SCC-2026-001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.boardNotificationReference").value("KVKK-SCC-2026-001"))
                .andExpect(jsonPath("$.kvkkNotifiedAt").isNotEmpty());

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "kvkkNotifiedAt", now.toString(),
                                "boardNotificationReference", "KVKK-SCC-2026-001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "kvkkNotifiedAt", now.toString(),
                                "boardNotificationReference", "KVKK-SCC-2026-CONFLICT"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .queryParam("asOf", now.toString())
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overdueCount").value(0));

        Instant afterExpiry = now.plus(200, ChronoUnit.DAYS);
        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .queryParam("asOf", afterExpiry.toString())
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiredCount").value(2));
    }

    @Test
    void notifyRejectsRevokedSafeguardAndEnforcesTenantIsolation() throws Exception {
        String tenantA = uniqueTenant("sfg-iso-a");
        String tenantB = uniqueTenant("sfg-iso-b");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        registerSafeguard(tenantA, "hubject", now.minus(1, ChronoUnit.DAYS), now.plus(60, ChronoUnit.DAYS));

        mockMvc.perform(post("/api/v1/safeguards/hubject/revoke")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kvkkNotifiedAt\":\"" + now + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_REVOKED"));

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .header("X-Tenant-Id", tenantB)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvaluated").value(0));

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenantB)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kvkkNotifiedAt\":\"" + now + "\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SAFEGUARD_NOT_FOUND"));
    }

    @Test
    void enforcesScaleQueryAndLatencyBudgetsAndRecordsSafeguardMetrics() throws Exception {
        String tenant = uniqueTenant("sfg-scale");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        registerSafeguard(tenant, "hubject", now.minus(8, ChronoUnit.DAYS), now.plus(90, ChronoUnit.DAYS));

        safeguardRepoCallCounter.set(0);
        long alertStartNs = System.nanoTime();
        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk());
        long alertLatencyMs = (System.nanoTime() - alertStartNs) / 1_000_000L;
        assertThat(safeguardRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerCheck);
        assertThat(alertLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        safeguardRepoCallCounter.set(0);
        long notifyStartNs = System.nanoTime();
        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kvkkNotifiedAt\":\"" + now + "\"}"))
                .andExpect(status().isOk());
        long notifyLatencyMs = (System.nanoTime() - notifyStartNs) / 1_000_000L;
        assertThat(safeguardRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerCheck);
        assertThat(notifyLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        assertThat(meterRegistry.get("consent.safeguard.alert.evaluated").counter().count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meterRegistry.get("consent.safeguard.notified").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void notifyIdempotencySupportsOmittedKvkkNotifiedAtRetries() throws Exception {
        String tenant = uniqueTenant("sfg-null-ts");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        registerSafeguard(
                tenant,
                "hubject",
                now.minus(8, ChronoUnit.DAYS),
                now.plus(90, ChronoUnit.DAYS));

        String idemKey = "sfg-null-ts-" + UUID.randomUUID();
        String body = objectMapper.writeValueAsString(Map.of(
                "boardNotificationReference", "KVKK-SCC-NULL-TS"));

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.kvkkNotifiedAt").isNotEmpty())
                .andExpect(jsonPath("$.boardNotificationReference").value("KVKK-SCC-NULL-TS"));

        Thread.sleep(5);

        mockMvc.perform(post("/api/v1/safeguards/hubject/notify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.boardNotificationReference").value("KVKK-SCC-NULL-TS"));
    }

    @Test
    void alertEvaluationFindsStaleOverdueSafeguardEvenWhenNewerHealthySafeguardsExist() throws Exception {
        String tenant = uniqueTenant("sfg-stale");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        registerSafeguard(
                tenant,
                "hubject",
                now.minus(12, ChronoUnit.DAYS),
                now.plus(180, ChronoUnit.DAYS));

        String healthyGireve = objectMapper.writeValueAsString(Map.of(
                "hubId", "gireve",
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-HEALTHY-GIREVE",
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minus(1, ChronoUnit.DAYS).toString(),
                "kvkkNotifiedAt", now.toString(),
                "effectiveFrom", now.minus(1, ChronoUnit.DAYS).toString(),
                "expiresAt", now.plus(365, ChronoUnit.DAYS).toString()));
        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(healthyGireve))
                .andExpect(status().isCreated());

        String healthyEclearing = objectMapper.writeValueAsString(Map.of(
                "hubId", "eclearing",
                "mechanism", SafeguardMechanism.ADEQUACY_DECISION.name(),
                "contractReference", "ADQ-HEALTHY-ECLEARING",
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minus(1, ChronoUnit.DAYS).toString(),
                "effectiveFrom", now.minus(1, ChronoUnit.DAYS).toString(),
                "expiresAt", now.plus(365, ChronoUnit.DAYS).toString()));
        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(healthyEclearing))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/safeguards/alerts")
                        .queryParam("asOf", now.toString())
                        .queryParam("limit", "1")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvaluated").value(1))
                .andExpect(jsonPath("$.overdueCount").value(1))
                .andExpect(jsonPath("$.alerts[0].hubId").value("hubject"))
                .andExpect(jsonPath("$.alerts[0].alertType").value("NOTIFICATION_OVERDUE"));
    }

    private void registerSafeguard(
            String tenant,
            String hubId,
            Instant signedAt,
            Instant expiresAt) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-ALERT-" + hubId,
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", signedAt.toString(),
                "effectiveFrom", signedAt.toString(),
                "expiresAt", expiresAt.toString()));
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

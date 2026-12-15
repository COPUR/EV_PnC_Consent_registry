package com.evpnc.consent.registry.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class AuditTrailIntegrationTest {

    @TestConfiguration
    static class QueryCountingConfig {
        @Bean
        static AtomicInteger auditRepoCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor auditTrailCountingProxy(AtomicInteger auditRepoCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName)
                        throws BeansException {
                    if (bean instanceof AuditTrailRepository repo) {
                        return Proxy.newProxyInstance(
                                AuditTrailRepository.class.getClassLoader(),
                                new Class<?>[] {AuditTrailRepository.class},
                                (proxy, method, args) -> {
                                    auditRepoCallCounter.incrementAndGet();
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
    private TenantSchemaExecutor schemaExecutor;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private AtomicInteger auditRepoCallCounter;

    @Value("${registry.audit.max-queries-per-query:8}")
    private int maxQueriesPerQuery;

    @Value("${registry.audit.max-operation-latency-ms:500}")
    private long maxOperationLatencyMs;

    @Test
    void recordsHashChainedLifecycleAuditWithTenYearRetentionAndPassesVerification() throws Exception {
        String tenant = uniqueTenant("audit-chain");
        registerActiveSafeguard(tenant, "hubject");
        String grantId = createGrant(tenant, "drv_audit_001", "hubject", "ROAMING_TOKEN_SYNC");

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Correlation-Id", "corr-audit-dec-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_audit_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"));

        mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_audit_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_audit_001",
                                "rightType", "ACCESS"))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_audit_001"))
                .andExpect(status().isOk());

        MvcResult eventsRes = mockMvc.perform(get("/api/v1/audit/events")
                        .queryParam("page", "0")
                        .queryParam("size", "20")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(5))
                .andReturn();

        JsonNode body = objectMapper.readTree(eventsRes.getResponse().getContentAsString());
        JsonNode events = body.get("events");
        int count = events.size();
        assertThat(events.get(count - 1).get("sequenceNumber").asLong()).isEqualTo(1L);
        assertThat(events.get(count - 1).get("prevHash").asString()).isEqualTo("0".repeat(64));
        for (int i = 0; i < count; i++) {
            JsonNode ev = events.get(i);
            assertThat(ev.get("schemaVersion").asString()).isEqualTo("1.0.0");
            assertThat(ev.get("hashAlgorithm").asString()).isEqualTo("SHA-256");
            assertThat(ev.get("recordHash").asString()).hasSize(64);
            assertThat(ev.get("sequenceNumber").asLong()).isEqualTo(count - i);
            Instant occurredAt = Instant.parse(ev.get("occurredAt").asString());
            Instant retentionUntil = Instant.parse(ev.get("retentionUntil").asString());
            assertThat(ChronoUnit.DAYS.between(occurredAt, retentionUntil)).isGreaterThanOrEqualTo(3650L);
            if (i + 1 < count) {
                assertThat(ev.get("prevHash").asString())
                        .isEqualTo(events.get(i + 1).get("recordHash").asString());
            }
        }

        mockMvc.perform(get("/api/v1/audit/events")
                        .queryParam("eventType", "GRANT_CREATED")
                        .queryParam("page", "0")
                        .queryParam("size", "2")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(1))
                .andExpect(jsonPath("$.events[0].eventType").value("GRANT_CREATED"))
                .andExpect(jsonPath("$.hasMore").value(false));

        mockMvc.perform(get("/api/v1/audit/verify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.verifiedCount").value(5))
                .andExpect(jsonPath("$.retentionDays").value(3650));
    }

    @Test
    void anchorsDailyWormRootIdempotentlyEnforcesDpoRoleAndPopulatesWormAnchor() throws Exception {
        String tenantA = uniqueTenant("audit-worm-a");
        String tenantB = uniqueTenant("audit-worm-b");
        registerActiveSafeguard(tenantA, "hubject");
        createGrant(tenantA, "drv_worm_001", "hubject", "ROAMING_TOKEN_SYNC");
        String anchorDate = LocalDate.now(ZoneOffset.UTC).toString();

        mockMvc.perform(post("/api/v1/audit/anchors/daily")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_worm_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"anchorDate\":\"" + anchorDate + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(get("/api/v1/audit/events")
                        .queryParam("subjectRef", "drv_worm_001")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_intruder_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        mockMvc.perform(get("/api/v1/audit/events")
                        .queryParam("subjectRef", "drv_worm_001")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_worm_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(1));

        String idemKey = "worm-anchor-" + UUID.randomUUID();
        MvcResult anchorRes = mockMvc.perform(post("/api/v1/audit/anchors/daily")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"anchorDate\":\"" + anchorDate + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.anchorDate").value(anchorDate))
                .andExpect(jsonPath("$.anchoredRecordCount").value(2))
                .andExpect(jsonPath("$.dailyRootHash").isNotEmpty())
                .andExpect(jsonPath("$.wormObjectUri").isNotEmpty())
                .andReturn();
        String dailyRootHash = objectMapper.readTree(anchorRes.getResponse().getContentAsString())
                .get("dailyRootHash").asString();

        mockMvc.perform(post("/api/v1/audit/anchors/daily")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"anchorDate\":\"" + anchorDate + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyRootHash").value(dailyRootHash));

        mockMvc.perform(get("/api/v1/audit/events")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[0].wormAnchor.anchorDate").value(anchorDate))
                .andExpect(jsonPath("$.events[0].wormAnchor.dailyRootHash").value(dailyRootHash));

        mockMvc.perform(get("/api/v1/audit/anchors")
                        .header("X-Tenant-Id", tenantB)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/v1/audit/anchors/" + anchorDate)
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyRootHash").value(dailyRootHash));

        mockMvc.perform(get("/api/v1/audit/anchors/1999-01-01")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORM_ANCHOR_NOT_FOUND"));

        createGrant(tenantA, "drv_worm_002", "hubject", "ROAMING_TOKEN_SYNC");
        mockMvc.perform(post("/api/v1/audit/anchors/daily")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"anchorDate\":\"" + anchorDate + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ANCHOR_ALREADY_EXISTS"));
    }

    @Test
    void verifyDetectsTamperedHashChainLinkAndRejectsTamperedRecord() throws Exception {
        String tenant = uniqueTenant("audit-tamper");
        registerActiveSafeguard(tenant, "hubject");
        createGrant(tenant, "drv_tamper_001", "hubject", "ROAMING_TOKEN_SYNC");

        schemaExecutor.executeInTenantSchemaVoid(TenantId.of(tenant), () ->
                jdbcTemplate.update(
                        "UPDATE audit_events SET outcome = 'DENY' WHERE sequence_number = 2"));

        mockMvc.perform(get("/api/v1/audit/verify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.brokenSequenceNumber").value(2));

        schemaExecutor.executeInTenantSchemaVoid(TenantId.of(tenant), () ->
                jdbcTemplate.update(
                        "UPDATE audit_events SET record_hash = ? WHERE sequence_number = 1",
                        "f".repeat(64)));

        mockMvc.perform(get("/api/v1/audit/verify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.brokenSequenceNumber").value(1));
    }

    @Test
    void enforcesLatencyBudgetsAndRecordsAuditMicrometerMetrics() throws Exception {
        String tenant = uniqueTenant("audit-scale");
        registerActiveSafeguard(tenant, "hubject");
        createGrant(tenant, "drv_scale_audit_01", "hubject", "ROAMING_TOKEN_SYNC");

        auditRepoCallCounter.set(0);
        long startNs = System.nanoTime();
        mockMvc.perform(get("/api/v1/audit/verify")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
        long verifyLatencyMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertThat(auditRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerQuery);
        assertThat(verifyLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        auditRepoCallCounter.set(0);
        long queryStartNs = System.nanoTime();
        mockMvc.perform(get("/api/v1/audit/events")
                        .queryParam("page", "0")
                        .queryParam("size", "1")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true));
        long queryLatencyMs = (System.nanoTime() - queryStartNs) / 1_000_000L;
        assertThat(auditRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerQuery);
        assertThat(queryLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        assertThat(meterRegistry.get("consent.audit.event.appended").counter().count())
                .isGreaterThanOrEqualTo(2.0);
        assertThat(meterRegistry.get("consent.audit.chain.verified").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }

    private String createGrant(
            String tenant,
            String driverRef,
            String hubId,
            String purposeCode) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driverRef,
                                "hubId", hubId,
                                "purposeCode", purposeCode))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("grantId").asString();
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-AUDIT-" + hubId,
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

    private static String uniqueTenant(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

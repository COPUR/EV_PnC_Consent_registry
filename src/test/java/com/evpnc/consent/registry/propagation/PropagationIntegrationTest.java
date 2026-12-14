package com.evpnc.consent.registry.propagation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class PropagationIntegrationTest {

    @TestConfiguration
    static class QueryCountingConfig {
        @Bean
        static AtomicInteger propagationRepositoryCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor propagationRepositoryCountingProxy(
                AtomicInteger propagationRepositoryCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof PropagationRepository repo) {
                        return Proxy.newProxyInstance(
                                PropagationRepository.class.getClassLoader(),
                                new Class<?>[] {PropagationRepository.class},
                                (proxy, method, args) -> {
                                    propagationRepositoryCallCounter.incrementAndGet();
                                    return method.invoke(repo, args);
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
    private AtomicInteger propagationRepositoryCallCounter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Value("${registry.propagation.max-queries-per-dispatch:15}")
    private int maxQueriesPerDispatch;

    @Value("${registry.propagation.max-queries-per-sla-summary:2}")
    private int maxQueriesPerSlaSummary;

    @Value("${registry.propagation.max-sla-latency-ms:500}")
    private long maxSlaLatencyMs;

    @Test
    void revokingGrantEnqueuesPendingTaskWith15MinuteSlaAndSupportsDispatchAndAck() throws Exception {
        String tenant = uniqueTenant("prop-flow");
        registerActiveSafeguard(tenant, "hubject");
        registerActiveSafeguard(tenant, "gireve");

        String grantHubject = createAndRevokeGrant(tenant, "drv_prop_001", "hubject");
        String grantGireve = createAndRevokeGrant(tenant, "drv_prop_002", "gireve");

        MvcResult pendingRes = mockMvc.perform(get("/api/v1/propagation/tasks?status=PENDING")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();

        JsonNode pendingTasks = objectMapper.readTree(pendingRes.getResponse().getContentAsString());
        JsonNode hubjectTask = findByField(pendingTasks, "grantId", grantHubject);
        JsonNode gireveTask = findByField(pendingTasks, "grantId", grantGireve);
        assertThat(hubjectTask).isNotNull();
        assertThat(gireveTask).isNotNull();

        Instant createdAt = Instant.parse(hubjectTask.get("createdAt").asString());
        Instant dueAt = Instant.parse(hubjectTask.get("dueAt").asString());
        assertThat(Duration.between(createdAt, dueAt)).isEqualTo(Duration.ofMinutes(15));
        assertThat(hubjectTask.get("grantVersion").asInt()).isEqualTo(2);
        assertThat(hubjectTask.get("attemptCount").asInt()).isZero();
        assertThat(hubjectTask.get("slaBreached").asBoolean()).isFalse();

        String hubjectTaskId = hubjectTask.get("taskId").asString();
        mockMvc.perform(post("/api/v1/propagation/tasks/" + hubjectTaskId + "/ack")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ackReference\":\"hubject-webhook-001\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.hubAckReference").value("hubject-webhook-001"))
                .andExpect(jsonPath("$.deliveredAt").isNotEmpty());

        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(1))
                .andExpect(jsonPath("$.deliveredCount").value(1))
                .andExpect(jsonPath("$.tasks[0].grantId").value(grantGireve))
                .andExpect(jsonPath("$.tasks[0].status").value("DELIVERED"))
                .andExpect(jsonPath("$.tasks[0].attemptCount").value(1));

        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(0));
    }

    @Test
    void revokingPncCertificateGrantTargetsPncPoolAndComputes99PctSlaSummary() throws Exception {
        String tenant = uniqueTenant("prop-pnc-pool");
        registerActiveSafeguard(tenant, "hubject");

        MvcResult createRes = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_pnc_pool_1",
                                "hubId", "hubject",
                                "purposeCode", "PNC_CERTIFICATE_PROVISIONING"))))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/v1/propagation/tasks?grantId=" + grantId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        propagationRepositoryCallCounter.set(0);
        mockMvc.perform(post("/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(2))
                .andExpect(jsonPath("$.deliveredCount").value(2));
        assertThat(propagationRepositoryCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerDispatch);
        assertThat(meterRegistry.find("evpnc.propagation.dispatch.attempts").counter()).isNotNull();

        propagationRepositoryCallCounter.set(0);
        long t0 = System.nanoTime();
        mockMvc.perform(get("/v1/propagation/sla-summary")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTasks").value(2))
                .andExpect(jsonPath("$.deliveredCount").value(2))
                .andExpect(jsonPath("$.withinSlaCount").value(2))
                .andExpect(jsonPath("$.compliancePct").value(100.0))
                .andExpect(jsonPath("$.meets99PctTarget").value(true));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertThat(propagationRepositoryCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerSlaSummary);
        assertThat(elapsedMs).isLessThan(maxSlaLatencyMs);

        mockMvc.perform(get("/v1/propagation/sla-summary")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER"))
                .andExpect(status().isForbidden());
    }

    @Test
    void enforcesRoleAuthorizationAndMultiTenantIsolationForPropagation() throws Exception {
        String tenantA = uniqueTenant("prop-iso-a");
        String tenantB = uniqueTenant("prop-iso-b");
        registerActiveSafeguard(tenantA, "hubject");
        registerActiveSafeguard(tenantB, "hubject");

        createAndRevokeGrant(tenantA, "drv_prop_a", "hubject");
        createAndRevokeGrant(tenantB, "drv_prop_b", "hubject");

        MvcResult tasksBRes = mockMvc.perform(get("/api/v1/propagation/tasks")
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andReturn();
        String taskIdB = objectMapper.readTree(tasksBRes.getResponse().getContentAsString())
                .get(0).get("taskId").asString();

        mockMvc.perform(get("/api/v1/propagation/tasks")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_prop_a"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_prop_a"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/api/v1/propagation/tasks/" + taskIdB + "/ack")
                        .header("X-Tenant-Id", tenantA)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_prop_a"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_AUTHORIZED"));

        mockMvc.perform(post("/api/v1/propagation/tasks/" + taskIdB + "/ack")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROPAGATION_TASK_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(1));

        mockMvc.perform(get("/api/v1/propagation/tasks?status=PENDING")
                        .header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].taskId").value(taskIdB));
    }

    @Test
    void supportsV1PropagationAliasRoutesAndExposesEscalationFields() throws Exception {
        String tenant = uniqueTenant("prop-v1-alias");
        registerActiveSafeguard(tenant, "hubject");
        String grantId = createAndRevokeGrant(tenant, "drv_prop_alias", "hubject");

        MvcResult listRes = mockMvc.perform(get("/v1/propagation/tasks?status=PENDING")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].grantId").value(grantId))
                .andExpect(jsonPath("$[0].escalated").value(false))
                .andReturn();
        String taskId = objectMapper.readTree(listRes.getResponse().getContentAsString())
                .get(0).get("taskId").asString();

        mockMvc.perform(post("/v1/propagation/dispatch")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(1))
                .andExpect(jsonPath("$.deliveredCount").value(1))
                .andExpect(jsonPath("$.escalatedCount").value(0))
                .andExpect(jsonPath("$.tasks[0].taskId").value(taskId))
                .andExpect(jsonPath("$.tasks[0].status").value("DELIVERED"));

        String ackGrantId = createAndRevokeGrant(tenant, "drv_prop_alias_ack", "hubject");
        MvcResult ackList = mockMvc.perform(get("/v1/propagation/tasks?grantId=" + ackGrantId)
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andReturn();
        String ackTaskId = objectMapper.readTree(ackList.getResponse().getContentAsString())
                .get(0).get("taskId").asString();

        mockMvc.perform(post("/v1/propagation/tasks/" + ackTaskId + "/ack")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ackReference\":\"v1-alias-ack\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.hubAckReference").value("v1-alias-ack"));
    }

    private String createAndRevokeGrant(String tenant, String driverRef, String hubId) throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", driverRef,
                                "hubId", hubId,
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\"}"))
                .andExpect(status().isOk());
        return grantId;
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now();
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-PROP-" + hubId,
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

    private static JsonNode findByField(JsonNode array, String field, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.get(field).asString())) {
                return item;
            }
        }
        return null;
    }

    private static String uniqueTenant(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

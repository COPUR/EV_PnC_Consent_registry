package com.evpnc.consent.registry.rights;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.notices.NoticeRepository;
import com.evpnc.consent.registry.receipts.ReceiptRepository;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Proxy;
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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class RightsScaleBudgetIntegrationTest {

    @TestConfiguration
    static class QueryCountingConfig {
        @Bean
        static AtomicInteger rightsRepoCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor rightsScaleCountingProxy(AtomicInteger rightsRepoCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName)
                        throws BeansException {
                    if (bean instanceof GrantRepository repo) {
                        return wrap(GrantRepository.class, repo, rightsRepoCallCounter);
                    }
                    if (bean instanceof RightsRepository repo) {
                        return wrap(RightsRepository.class, repo, rightsRepoCallCounter);
                    }
                    if (bean instanceof NoticeRepository repo) {
                        return wrap(NoticeRepository.class, repo, rightsRepoCallCounter);
                    }
                    if (bean instanceof ReceiptRepository repo) {
                        return wrap(ReceiptRepository.class, repo, rightsRepoCallCounter);
                    }
                    return bean;
                }
            };
        }

        private static <T> T wrap(Class<T> type, T target, AtomicInteger counter) {
            return type.cast(Proxy.newProxyInstance(
                    type.getClassLoader(),
                    new Class<?>[] {type},
                    (proxy, method, args) -> {
                        counter.incrementAndGet();
                        return method.invoke(target, args);
                    }));
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AtomicInteger rightsRepoCallCounter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Value("${registry.rights.max-queries-per-export}")
    private int maxQueriesPerExport;

    @Value("${registry.rights.max-queries-per-reconfirm}")
    private int maxQueriesPerReconfirm;

    @Value("${registry.rights.max-operation-latency-ms}")
    private long maxOperationLatencyMs;

    @Test
    void exportAndReconfirmEnforceQueryAndLatencyBudgetsEmitMetricsAndRejectRevokedGrants()
            throws Exception {
        String tenant = "tr-rights-scale-" + UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "hubId", "hubject",
                                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                                "contractReference", "SCC-SCALE-HUB",
                                "status", SafeguardStatus.ACTIVE.name(),
                                "signedAt", now.minusSeconds(3600).toString(),
                                "kvkkNotifiedAt", now.minusSeconds(1800).toString(),
                                "effectiveFrom", now.minusSeconds(3600).toString(),
                                "expiresAt", now.plusSeconds(86400).toString()))))
                .andExpect(status().isCreated());

        String grantId = null;
        for (int i = 0; i < 25; i++) {
            String hub = i % 2 == 0 ? "hubject" : "gireve";
            String purpose = i % 2 == 0 ? "ROAMING_TOKEN_SYNC" : "ROAMING_SESSION_AUTH";
            if (i == 0) {
                mockMvc.perform(post("/api/v1/safeguards")
                                .header("X-Tenant-Id", tenant)
                                .header("X-Principal-Role", "DPO")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "hubId", "gireve",
                                        "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                                        "contractReference", "SCC-SCALE-GIREVE",
                                        "status", SafeguardStatus.ACTIVE.name(),
                                        "signedAt", now.minusSeconds(3600).toString(),
                                        "kvkkNotifiedAt", now.minusSeconds(1800).toString(),
                                        "effectiveFrom", now.minusSeconds(3600).toString(),
                                        "expiresAt", now.plusSeconds(86400).toString()))))
                        .andExpect(status().isCreated());
            }
            MvcResult grantRes = mockMvc.perform(post("/api/v1/grants")
                            .header("X-Tenant-Id", tenant)
                            .header("X-Principal-Role", "DRIVER")
                            .header("X-Principal-Id", "drv_scale_01")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "driverRef", "drv_scale_01",
                                    "hubId", hub,
                                    "purposeCode", purpose,
                                    "language", "tr"))))
                    .andExpect(status().isCreated())
                    .andReturn();
            if (i == 0) {
                grantId = objectMapper.readTree(grantRes.getResponse().getContentAsString())
                        .get("grantId").asString();
            }
        }

        mockMvc.perform(post("/api/v1/notices")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "noticeVersion", "v2.0.0",
                                "language", "tr",
                                "title", "Scale Material Notice",
                                "content", "Material disclosure change for roaming transfers.",
                                "materialChange", true))))
                .andExpect(status().isCreated());

        MvcResult accessRes = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_scale_01",
                                "rightType", "ACCESS"))))
                .andExpect(status().isCreated())
                .andReturn();
        String requestId = objectMapper.readTree(accessRes.getResponse().getContentAsString())
                .get("requestId").asString();

        rightsRepoCallCounter.set(0);
        long exportStartNs = System.nanoTime();
        mockMvc.perform(get("/api/v1/rights/requests/" + requestId + "/export")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.grants.length()").value(25))
                .andExpect(jsonPath("$.receipts.length()").value(25))
                .andExpect(jsonPath("$.pendingReconfirmations.length()").value(13));
        long exportLatencyMs = (System.nanoTime() - exportStartNs) / 1_000_000L;
        assertThat(rightsRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerExport);
        assertThat(exportLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        mockMvc.perform(get("/api/v1/rights/requests/" + requestId + "/export")
                        .queryParam("page", "0")
                        .queryParam("size", "10")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.pageSize").value(10))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.truncated").value(true))
                .andExpect(jsonPath("$.nextPage").value(1))
                .andExpect(jsonPath("$.grants.length()").value(10))
                .andExpect(jsonPath("$.receipts.length()").value(10));

        mockMvc.perform(get("/api/v1/rights/requests/" + requestId + "/export")
                        .queryParam("page", "2")
                        .queryParam("size", "10")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.grants.length()").value(5))
                .andExpect(jsonPath("$.receipts.length()").value(5));

        rightsRepoCallCounter.set(0);
        long slaStartNs = System.nanoTime();
        mockMvc.perform(get("/api/v1/rights/requests/sla-summary")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvaluated").value(1));
        long slaLatencyMs = (System.nanoTime() - slaStartNs) / 1_000_000L;
        assertThat(rightsRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerReconfirm);
        assertThat(slaLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\",\"source\":\"EDEVLET_BRIDGE\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SOURCE_ROLE_FORBIDDEN"));

        rightsRepoCallCounter.set(0);
        long reconfirmStartNs = System.nanoTime();
        String idemKey = "scale-reconf-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
        long reconfirmLatencyMs = (System.nanoTime() - reconfirmStartNs) / 1_000_000L;
        assertThat(rightsRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerReconfirm);
        assertThat(reconfirmLatencyMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v9.9.9\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/reconfirm")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_scale_01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedNoticeVersion\":\"v2.0.0\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GRANT_NOT_ACTIVE"));

        assertThat(meterRegistry.get("consent.rights.notice.material.published").counter().count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meterRegistry.get("consent.rights.grant.reconfirmed").counter().count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meterRegistry.get("consent.rights.export.generated").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }
}

package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.receipts.ConsentReceipt;
import com.evpnc.consent.registry.receipts.ReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptSigningService;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.nimbusds.jose.jwk.JWKSet;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class GrantHistoryScaleIntegrationTest {

    @TestConfiguration
    static class IoCountingConfig {
        @Bean
        static AtomicInteger grantHistoryRepoCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor grantHistoryCountingProxy(AtomicInteger grantHistoryRepoCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName)
                        throws BeansException {
                    if (bean instanceof GrantRepository repo) {
                        return Proxy.newProxyInstance(
                                GrantRepository.class.getClassLoader(),
                                new Class<?>[] {GrantRepository.class},
                                (proxy, method, args) -> {
                                    grantHistoryRepoCallCounter.incrementAndGet();
                                    try {
                                        return method.invoke(repo, args);
                                    } catch (InvocationTargetException ex) {
                                        throw ex.getCause();
                                    }
                                });
                    }
                    if (bean instanceof ReceiptRepository repo) {
                        return Proxy.newProxyInstance(
                                ReceiptRepository.class.getClassLoader(),
                                new Class<?>[] {ReceiptRepository.class},
                                (proxy, method, args) -> {
                                    grantHistoryRepoCallCounter.incrementAndGet();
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
    private AtomicInteger grantHistoryRepoCallCounter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ReceiptSigningService receiptSigningService;

    @Value("${registry.grants.max-queries-per-history:4}")
    private int maxQueriesPerHistory;

    @Value("${registry.grants.max-operation-latency-ms:500}")
    private long maxOperationLatencyMs;

    @Test
    void returnsChronologicalGrantHistoryWithVerifiableIso27560JwsReceiptsAndEnforcesBounds()
            throws Exception {
        String tenant = "k03-hist-" + UUID.randomUUID().toString().substring(0, 8);
        registerActiveSafeguard(tenant, "hubject");

        MvcResult created = mockMvc.perform(post("/api/v1/grants")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_k03_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_k03_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isCreated())
                .andReturn();
        String grantId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("grantId").asString();

        mockMvc.perform(post("/api/v1/grants/" + grantId + "/revoke")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_k03_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reasonCode\":\"USER_WITHDREW_CONSENT\",\"reasonDetail\":\"K-03 history\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/history")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_other_999"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PRINCIPAL_DRIVER_MISMATCH"));

        grantHistoryRepoCallCounter.set(0);
        long startNs = System.nanoTime();
        MvcResult historyRes = mockMvc.perform(get("/api/v1/grants/" + grantId + "/history")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", "drv_k03_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grant.grantId").value(grantId))
                .andExpect(jsonPath("$.grant.status").value("REVOKED"))
                .andExpect(jsonPath("$.receipts.length()").value(2))
                .andExpect(jsonPath("$.receipts[0].version").value(1))
                .andExpect(jsonPath("$.receipts[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.receipts[1].version").value(2))
                .andExpect(jsonPath("$.receipts[1].status").value("REVOKED"))
                .andExpect(jsonPath("$.revocationEvents.length()").value(1))
                .andExpect(jsonPath("$.truncated").value(false))
                .andReturn();
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertThat(grantHistoryRepoCallCounter.get()).isLessThanOrEqualTo(maxQueriesPerHistory);
        assertThat(elapsedMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        MvcResult jwksRes = mockMvc.perform(get("/.well-known/receipt-jwks.json"))
                .andExpect(status().isOk())
                .andReturn();
        JWKSet jwkSet = JWKSet.parse(jwksRes.getResponse().getContentAsString());
        assertThat(jwkSet.getKeys()).isNotEmpty();

        JsonNode histJson = objectMapper.readTree(historyRes.getResponse().getContentAsString());
        for (JsonNode receiptNode : histJson.get("receipts")) {
            ConsentReceipt receipt = objectMapper.treeToValue(receiptNode, ConsentReceipt.class);
            assertThat(receiptSigningService.verify(receipt)).isTrue();
            assertThat(receipt.schemaVersion()).isEqualTo("ISO/IEC TS 27560:2023");
            assertThat(receipt.jws().alg()).isEqualTo("ES256");
            assertThat(jwkSet.getKeyByKeyId(receipt.jws().kid())).isNotNull();
        }

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/receipts")
                        .queryParam("limit", "1")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        mockMvc.perform(get("/api/v1/grants/" + grantId + "/history")
                        .queryParam("limit", "1")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receipts.length()").value(1))
                .andExpect(jsonPath("$.truncated").value(true));

        assertThat(meterRegistry.get("consent.grant.history.queried").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void boundedPagedListGrantsFiltersInDbWithoutExceedingScaleQueryBudget() throws Exception {
        String tenant = "k03-list-" + UUID.randomUUID().toString().substring(0, 8);
        registerActiveSafeguard(tenant, "hubject");

        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/grants")
                            .header("X-Tenant-Id", tenant)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "driverRef", "drv_list_001",
                                    "hubId", "hubject",
                                    "purposeCode", "ROAMING_TOKEN_SYNC"))))
                    .andExpect(status().isCreated());
        }

        grantHistoryRepoCallCounter.set(0);
        mockMvc.perform(get("/api/v1/grants")
                        .queryParam("driverRef", "drv_list_001")
                        .queryParam("hubId", "hubject")
                        .queryParam("page", "0")
                        .queryParam("size", "2")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(grantHistoryRepoCallCounter.get()).isLessThanOrEqualTo(2);
        assertThat(meterRegistry.get("consent.grant.listed").counter().count())
                .isGreaterThanOrEqualTo(1.0);
    }

    private void registerActiveSafeguard(String tenant, String hubId) throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String payload = objectMapper.writeValueAsString(Map.of(
                "hubId", hubId,
                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                "contractReference", "SCC-K03-" + hubId,
                "status", SafeguardStatus.ACTIVE.name(),
                "signedAt", now.minus(1, ChronoUnit.DAYS).toString(),
                "kvkkNotifiedAt", now.toString(),
                "effectiveFrom", now.minus(1, ChronoUnit.DAYS).toString(),
                "expiresAt", now.plus(90, ChronoUnit.DAYS).toString()));
        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
    }
}

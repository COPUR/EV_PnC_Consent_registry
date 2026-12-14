package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "registry.consent-source.default-source=MOBILE_APP",
    "registry.consent-source.edevlet-bridge-enabled=true",
    "registry.consent-source.fail-closed-conflict=true"
})
@AutoConfigureMockMvc
class ConsentSourceIntegrationTest {

    @TestConfiguration
    static class QueryCountingConfig {
        @Bean
        static AtomicInteger repositoryCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor grantRepositoryCountingProxy(AtomicInteger repositoryCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof GrantRepository repo) {
                        return Proxy.newProxyInstance(
                                GrantRepository.class.getClassLoader(),
                                new Class<?>[] {GrantRepository.class},
                                (proxy, method, args) -> {
                                    repositoryCallCounter.incrementAndGet();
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
    private ConsentSourceProperties consentSourceProperties;

    @Autowired
    private AtomicInteger repositoryCallCounter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void ingestsAppAndEdevletEventsIdempotentlyAndFailsClosedDecisionWithinLatencyBudget() throws Exception {
        String tenant = "tr-src-" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/v1/safeguards")
                        .header("X-Tenant-Id", tenant)
                        .header("Idempotency-Key", "sfg-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "hubId", "hubject",
                                "mechanism", SafeguardMechanism.KVKK_STANDARD_CONTRACT.name(),
                                "contractReference", "SCC-2026-TR",
                                "status", SafeguardStatus.ACTIVE.name(),
                                "effectiveFrom", Instant.now().minusSeconds(60).toString(),
                                "expiresAt", Instant.now().plusSeconds(86400).toString()))))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/v1/consent-sources/status").header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSource").value("MOBILE_APP"))
                .andExpect(jsonPath("$.edevletBridgeEnabled").value(true));

        String grantBody = objectMapper.writeValueAsString(Map.of(
                "sourceEventId", "src-evt-grant-1",
                "action", "GRANT",
                "driverRef", "drv_src_001",
                "hubId", "hubject",
                "purposeCode", "ROAMING_TOKEN_SYNC",
                "dataCategories", Set.of("OCPI_TOKEN_UID")));
        repositoryCallCounter.set(0);
        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.source").value("MOBILE_APP"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.deduplicated").value(false));
        assertThat(repositoryCallCounter.get()).isLessThanOrEqualTo(consentSourceProperties.getMaxQueriesPerIngest());

        repositoryCallCounter.set(0);
        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deduplicated").value(true));
        assertThat(repositoryCallCounter.get()).isLessThanOrEqualTo(consentSourceProperties.getMaxQueriesPerIngest());

        repositoryCallCounter.set(0);
        long t0 = System.nanoTime();
        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_src_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "requestedDataCategories", Set.of("OCPI_TOKEN_UID")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PERMIT"));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertThat(elapsedMs).isLessThan(consentSourceProperties.getMaxDecisionLatencyMs());
        assertThat(repositoryCallCounter.get()).isLessThanOrEqualTo(consentSourceProperties.getMaxQueriesPerEvaluate());

        assertThat(meterRegistry.find("evpnc.consent_source.ingest.requests").counter()).isNotNull();
        assertThat(meterRegistry.find("evpnc.consent_source.ingest.duration").timer()).isNotNull();

        mockMvc.perform(post("/v1/consent-sources/events")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourceEventId", "src-evt-mcs-rev-1",
                                "source", "EDEVLET_BRIDGE",
                                "action", "REVOKE",
                                "driverRef", "drv_src_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.mostRestrictiveApplied").value(true));

        mockMvc.perform(post("/api/v1/decisions/evaluate")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "driverRef", "drv_src_001",
                                "hubId", "hubject",
                                "purposeCode", "ROAMING_TOKEN_SYNC",
                                "requestedDataCategories", Set.of("OCPI_TOKEN_UID")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DENY"))
                .andExpect(jsonPath("$.reasonCode").value("GRANT_REVOKED"));

        consentSourceProperties.setEndpointEnabled(false);
        try {
            mockMvc.perform(post("/v1/consent-sources/events")
                            .header("X-Tenant-Id", tenant)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(grantBody))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CONSENT_SOURCE_ENDPOINT_DISABLED"));
        } finally {
            consentSourceProperties.setEndpointEnabled(true);
        }
    }
}

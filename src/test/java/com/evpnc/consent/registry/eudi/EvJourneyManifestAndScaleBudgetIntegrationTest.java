package com.evpnc.consent.registry.eudi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.dataact.DataActShare;
import com.evpnc.consent.registry.dataact.DataActShareStatus;
import com.evpnc.consent.registry.dataact.JdbcDataActShareRepository;
import com.evpnc.consent.registry.dataact.SpringDataDataActShareRepository;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:evj_scale_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class EvJourneyManifestAndScaleBudgetIntegrationTest {

    @TestConfiguration
    static class EvjQueryCountingConfig {
        @Bean
        static AtomicInteger evjRepoCallCounter() {
            return new AtomicInteger();
        }

        @Bean
        static BeanPostProcessor evjScaleCountingProxy(AtomicInteger evjRepoCallCounter) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof SpringDataDataActShareRepository repo) {
                        return wrap(SpringDataDataActShareRepository.class, repo, evjRepoCallCounter);
                    }
                    if (bean instanceof SpringDataEudiPidBindingRepository repo) {
                        return wrap(SpringDataEudiPidBindingRepository.class, repo, evjRepoCallCounter);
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
                        try {
                            return method.invoke(target, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getCause();
                        }
                    }));
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcDataActShareRepository dataActRepository;
    @Autowired private JdbcEudiIdentityRepository eudiRepository;
    @Autowired private AtomicInteger evjRepoCallCounter;
    @Autowired private MeterRegistry meterRegistry;

    @Value("${registry.evj.default-page-size:0}")
    private int defaultPageSize;

    @Value("${registry.evj.max-list-window:0}")
    private int maxListWindow;

    @Value("${registry.evj.max-queries-per-list:0}")
    private int maxQueriesPerList;

    @Value("${registry.evj.max-operation-latency-ms:0}")
    private long maxOperationLatencyMs;

    @Test
    void apiManifestJava25ReleaseAndEvjHotPathGuardrailsAreValid() throws Exception {
        String manifest = Files.readString(Path.of("api-manifest.yaml"));
        assertThat(manifest)
                .contains("CON-39")
                .contains("openapi/ev-eudi-pid-v1.yaml")
                .contains("openapi/ev-data-act-sharing-v1.yaml")
                .contains("openapi/ev-mandate-mcp-v1.yaml")
                .contains("asyncapi/ev-data-act-events-v1.yaml")
                .contains("asyncapi/ev-eudi-pid-events-v1.yaml");

        String buildGradle = Files.readString(Path.of("build.gradle"));
        assertThat(buildGradle)
                .contains("options.release.set(25)")
                .doesNotContain("JavaLanguageVersion.of(26)");

        for (String pkg : List.of("dataact", "eudi", "guest", "mandate")) {
            Path dir = Path.of("src/main/java/com/evpnc/consent/registry", pkg);
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    String src = Files.readString(file);
                    assertThat(src)
                            .as("Hot-path EV-J package must not scan filesystem: %s", file)
                            .doesNotContain("Files.walk")
                            .doesNotContain("Files.list")
                            .doesNotContain("DirectoryStream")
                            .doesNotContain("listFiles");
                }
            }
        }
    }

    @Test
    void dataActSharesAndEudiBindingsEnforceBoundedPaginationAndIoBudgets() throws Exception {
        assertThat(defaultPageSize).isBetween(1, 200);
        assertThat(maxListWindow).isBetween(10, 500);
        assertThat(maxQueriesPerList).isBetween(1, 10);
        assertThat(maxOperationLatencyMs).isPositive();

        String tenant = "tr-evj-" + UUID.randomUUID().toString().substring(0, 8);
        TenantId tenantId = TenantId.of(tenant);
        String driver = "drv_scale_01";
        Instant now = Instant.now();

        eudiRepository.saveIssuer(new TrustedPidIssuer(
                tenantId, "tr-nvi-scale", "Scale Issuer", "{\"kty\":\"EC\"}", "jwk-tp-1", "HIGH", true, now));

        for (int i = 0; i < 4; i++) {
            dataActRepository.saveShare(new DataActShare(
                    UUID.randomUUID(), tenantId, driver, "veh_scale_" + i, "fleet-eu", "Fleet EU",
                    "hubject", "DATA_ACT_SHARE", UUID.randomUUID(), null,
                    Set.of("CHARGING_SESSION_DATA"), DataActShareStatus.ACTIVE, true, driver,
                    now, null, null, now.plus(30, ChronoUnit.DAYS), now.plusMillis(i), now.plusMillis(i)));

            eudiRepository.saveBinding(new EudiPidBinding(
                    UUID.randomUUID(), tenantId, driver, "TR-EVP-SC0" + i + "-1", "tr-nvi-scale",
                    "sha256:cred-" + i, "holder-tp-" + i, "HIGH",
                    EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING, EudiPidBindingStatus.BOUND,
                    null, null, null, null, now.plusMillis(i), now.plusMillis(i)));
        }

        evjRepoCallCounter.set(0);
        long t0 = System.nanoTime();
        mockMvc.perform(get("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .param("driverRef", driver)
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        long shareElapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertThat(evjRepoCallCounter.get()).isBetween(1, maxQueriesPerList);
        assertThat(shareElapsedMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        mockMvc.perform(get("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .param("page", "0")
                        .param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIST_BOUNDS"));

        mockMvc.perform(get("/v1/data-act/shares")
                        .header("X-Tenant-Id", tenant)
                        .param("page", "-1")
                        .param("size", "2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIST_BOUNDS"));

        evjRepoCallCounter.set(0);
        long t1 = System.nanoTime();
        mockMvc.perform(get("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .param("driverRef", driver)
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        long bindingElapsedMs = (System.nanoTime() - t1) / 1_000_000L;
        assertThat(evjRepoCallCounter.get()).isBetween(1, maxQueriesPerList);
        assertThat(bindingElapsedMs).isLessThanOrEqualTo(maxOperationLatencyMs);

        mockMvc.perform(get("/v1/identity/eudi/bindings")
                        .header("X-Tenant-Id", tenant)
                        .param("page", "0")
                        .param("size", String.valueOf(maxListWindow + 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LIST_BOUNDS"));

        assertThat(meterRegistry.find("evpnc.registry.evj.list").timer()).isNotNull();
    }
}

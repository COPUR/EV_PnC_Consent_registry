package com.evpnc.consent.registry.rights;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.evpnc.consent.registry.dataact.DataActShare;
import com.evpnc.consent.registry.dataact.DataActShareStatus;
import com.evpnc.consent.registry.dataact.JdbcDataActShareRepository;
import com.evpnc.consent.registry.eudi.EudiLegalBasis;
import com.evpnc.consent.registry.eudi.EudiPidBinding;
import com.evpnc.consent.registry.eudi.EudiPidBindingStatus;
import com.evpnc.consent.registry.eudi.JdbcEudiIdentityRepository;
import com.evpnc.consent.registry.mandate.AgentMandate;
import com.evpnc.consent.registry.mandate.JdbcMandateRepository;
import com.evpnc.consent.registry.mandate.MandateStatus;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * CON-36 EV-UC (EV-12, EV-13, EV-14, EV-19) test-first verification that KVKK Art. 11
 * WITHDRAWAL and ERASURE rights resolutions cascade to Data Act shares, EV wallet mandates,
 * and (for ERASURE only) EUDI PID bindings with bounded DB queries and Micrometer counters.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:rights_con36_it;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "registry.rights.max-list-window=2",
        "registry.evj.max-list-window=2",
        "registry.evj.default-page-size=2"
})
@AutoConfigureMockMvc
class RightsCon36CascadeIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcDataActShareRepository dataActRepository;
    @Autowired private JdbcMandateRepository mandateRepository;
    @Autowired private JdbcEudiIdentityRepository eudiRepository;
    @Autowired private MeterRegistry meterRegistry;

    @Test
    void rc01WithdrawalCascadesToDataActSharesAndMandatesWhileKeepingStatutoryEudiBindingActive()
            throws Exception {
        String tenant = "tr-con36-wd-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_con36_wd_01";
        TenantId tid = TenantId.of(tenant);
        Instant now = Instant.now();

        String requestId = submitRightsRequest(tenant, driver, "WITHDRAWAL");
        UUID shareId = seedActiveDataActShare(tid, driver, now);
        UUID mandateId = seedActiveMandate(tid, driver, now);
        UUID bindingId = seedActiveEudiBinding(tid, driver, now);
        resolveRightsRequest(tenant, requestId);
        assertThat(requestId).isNotBlank();

        DataActShare shareAfter = dataActRepository.findShare(tid, shareId).orElseThrow();
        assertThat(shareAfter.status()).isEqualTo(DataActShareStatus.REVOKED);

        AgentMandate mandateAfter = mandateRepository.findMandate(tid, mandateId).orElseThrow();
        assertThat(mandateAfter.status()).isEqualTo(MandateStatus.REVOKED);

        // Non-consent statutory EUDI PID onboarding binding must stay BOUND on WITHDRAWAL.
        EudiPidBinding bindingAfter = eudiRepository.findBinding(tid, bindingId).orElseThrow();
        assertThat(bindingAfter.status()).isEqualTo(EudiPidBindingStatus.BOUND);
    }

    @Test
    void rc01ErasureCascadesToDataActSharesMandatesAndEudiPidBindingsWithMetrics() throws Exception {
        String tenant = "tr-con36-er-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_con36_er_01";
        TenantId tid = TenantId.of(tenant);
        Instant now = Instant.now();

        String requestId = submitRightsRequest(tenant, driver, "ERASURE");
        UUID shareId = seedActiveDataActShare(tid, driver, now);
        UUID mandateId = seedActiveMandate(tid, driver, now);
        UUID bindingId = seedActiveEudiBinding(tid, driver, now);
        resolveRightsRequest(tenant, requestId);
        assertThat(requestId).isNotBlank();

        assertThat(dataActRepository.findShare(tid, shareId).orElseThrow().status())
                .isEqualTo(DataActShareStatus.REVOKED);
        assertThat(mandateRepository.findMandate(tid, mandateId).orElseThrow().status())
                .isEqualTo(MandateStatus.REVOKED);
        assertThat(eudiRepository.findBinding(tid, bindingId).orElseThrow().status())
                .isEqualTo(EudiPidBindingStatus.REVOKED);

        assertThat(meterRegistry.find("evpnc.registry.rights.cascade.revoked").counter()).isNotNull();
        assertThat(meterRegistry.find("evpnc.registry.rights.cascade.revoked").counter().count())
                .isGreaterThanOrEqualTo(3.0d);
    }

    @Test
    void rc01MultiPageCascadeDrainsBeyondWindowAndTargetGrantIdsScopeLeavesOthersActive() throws Exception {
        String tenant = "tr-con36-pg-" + UUID.randomUUID().toString().substring(0, 8);
        String driver = "drv_con36_pg_01";
        TenantId tid = TenantId.of(tenant);
        Instant now = Instant.now();

        UUID targetGrantId = UUID.randomUUID();
        UUID otherGrantId = UUID.randomUUID();
        String scopedReqBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", driver,
                "rightType", "WITHDRAWAL",
                "targetGrantIds", Set.of(targetGrantId),
                "reason", "Scoped withdrawal",
                "preferredLanguage", "tr",
                "channel", "MOBILE_APP"));
        MvcResult scopedSub = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver)
                        .header("Idempotency-Key", "idem-scoped-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(scopedReqBody))
                .andExpect(status().isCreated())
                .andReturn();
        String scopedReqId = objectMapper.readTree(scopedSub.getResponse().getContentAsString())
                .get("requestId").asString();

        UUID targetShareId = seedActiveDataActShareForGrant(tid, driver, targetGrantId, now);
        UUID otherShareId = seedActiveDataActShareForGrant(tid, driver, otherGrantId, now);
        UUID keptMandateId = seedActiveMandate(tid, driver, now);
        resolveRightsRequest(tenant, scopedReqId);

        assertThat(dataActRepository.findShare(tid, targetShareId).orElseThrow().status())
                .isEqualTo(DataActShareStatus.REVOKED);
        assertThat(dataActRepository.findShare(tid, otherShareId).orElseThrow().status())
                .isEqualTo(DataActShareStatus.ACTIVE);
        assertThat(mandateRepository.findMandate(tid, keptMandateId).orElseThrow().status())
                .isEqualTo(MandateStatus.ACTIVE);

        // Full ERASURE with 3 mandates (> max-list-window=2) revokes across both page 0 and page 1.
        String fullReqId = submitRightsRequest(tenant, driver, "ERASURE");
        UUID mandate2 = seedActiveMandate(tid, driver, now.plusSeconds(1));
        UUID mandate3 = seedActiveMandate(tid, driver, now.plusSeconds(2));
        resolveRightsRequest(tenant, fullReqId);

        assertThat(dataActRepository.findShare(tid, otherShareId).orElseThrow().status())
                .isEqualTo(DataActShareStatus.REVOKED);
        assertThat(mandateRepository.findMandate(tid, keptMandateId).orElseThrow().status())
                .isEqualTo(MandateStatus.REVOKED);
        assertThat(mandateRepository.findMandate(tid, mandate2).orElseThrow().status())
                .isEqualTo(MandateStatus.REVOKED);
        assertThat(mandateRepository.findMandate(tid, mandate3).orElseThrow().status())
                .isEqualTo(MandateStatus.REVOKED);
    }

    private String submitRightsRequest(String tenant, String driver, String rightType) throws Exception {
        String submitBody = objectMapper.writeValueAsString(Map.of(
                "driverRef", driver,
                "rightType", rightType,
                "reason", "CON-36 automated rights cascade verification",
                "preferredLanguage", "tr",
                "channel", "MOBILE_APP"));

        MvcResult submitRes = mockMvc.perform(post("/api/v1/rights/requests")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DRIVER")
                        .header("X-Principal-Id", driver)
                        .header("Idempotency-Key", "idem-sub-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(submitRes.getResponse().getContentAsString())
                .get("requestId").asString();
    }

    private void resolveRightsRequest(String tenant, String requestId) throws Exception {
        mockMvc.perform(post("/api/v1/rights/requests/" + requestId + "/resolve")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Principal-Role", "DPO")
                        .header("X-Principal-Id", "dpo_lead_01")
                        .header("Idempotency-Key", "idem-res-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"resolutionSummary\":\"Approved\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));
    }

    private UUID seedActiveDataActShare(TenantId tenantId, String driver, Instant now) {
        return seedActiveDataActShareForGrant(tenantId, driver, UUID.randomUUID(), now);
    }

    private UUID seedActiveDataActShareForGrant(
            TenantId tenantId, String driver, UUID grantId, Instant now) {
        UUID shareId = UUID.randomUUID();
        DataActShare share = new DataActShare(
                shareId, tenantId, driver, "veh_1", "rcp-fleet", "Fleet Analytics", "hubject",
                "DATA_ACT_VEHICLE_CHARGING_SHARE", grantId, null,
                Set.of("VEHICLE_TELEMETRY_SUMMARY", "CDR_SUMMARY"),
                DataActShareStatus.ACTIVE, true, driver, now, null, null,
                now.plusSeconds(86400), now, now);
        return dataActRepository.saveShare(share).shareId();
    }

    private UUID seedActiveMandate(TenantId tenantId, String driver, Instant now) {
        UUID mandateId = UUID.randomUUID();
        AgentMandate mandate = new AgentMandate(
                mandateId, tenantId, "agent-evj2", driver, "veh_1", MandateStatus.ACTIVE,
                Set.of("ev.charging.preauthorize"), 50000L, 150000L, 1000000L, "TRY",
                Set.of("hubject"), now.plusSeconds(86400), null, null, now, now);
        return mandateRepository.saveMandate(mandate).mandateId();
    }

    private UUID seedActiveEudiBinding(TenantId tenantId, String driver, Instant now) {
        UUID bindingId = UUID.randomUUID();
        EudiPidBinding binding = new EudiPidBinding(
                bindingId, tenantId, driver, "TR-EVP-C00099-1", "tr-nvi-eudi-pid",
                "hash-" + UUID.randomUUID(), "holder-jwk-" + UUID.randomUUID(), "HIGH",
                EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING, EudiPidBindingStatus.BOUND,
                null, null, null, null, now, now);
        return eudiRepository.saveBinding(binding).bindingId();
    }
}

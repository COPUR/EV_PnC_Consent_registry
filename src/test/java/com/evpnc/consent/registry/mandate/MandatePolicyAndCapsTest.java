package com.evpnc.consent.registry.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MandatePolicyAndCapsTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    void enforcesSpendCapsAllowListScopeExpiryAndRevocation() {
        AgentMandate mandate = new AgentMandate(
                UUID.randomUUID(), TenantId.of("tr-evpnc-emsp-01"), "agent-ev-01", "drv_001", "veh_tr_01",
                MandateStatus.ACTIVE, Set.of("ev.charging.preauthorize", "ev.consent.evaluate"),
                5000L, 10000L, 30000L, "TRY", Set.of("hubject"), NOW.plusSeconds(3600), null, null, NOW, NOW);

        assertThat(mandate.effectiveStatusAt(NOW)).isEqualTo(MandateStatus.ACTIVE);
        assertThat(mandate.effectiveStatusAt(NOW.plusSeconds(3601))).isEqualTo(MandateStatus.EXPIRED);
        assertThat(mandate.permitsScope("ev.charging.preauthorize")).isTrue();
        assertThat(mandate.permitsScope("ev.rights.submit")).isFalse();
        assertThat(mandate.permitsCounterparty(" HUBJECT ")).isTrue();
        assertThat(mandate.permitsCounterparty("gireve")).isFalse();

        AgentMandate revoked = mandate.revoke("Driver revoked agent access", NOW.plusSeconds(10));
        assertThat(revoked.status()).isEqualTo(MandateStatus.REVOKED);
        assertThat(revoked.effectiveStatusAt(NOW.plusSeconds(15))).isEqualTo(MandateStatus.REVOKED);
        assertThat(revoked.revocationReason()).isEqualTo("Driver revoked agent access");
    }

    @Test
    void rejectsInvalidCapHierarchyOrBlankAgentFields() {
        assertThatThrownBy(() -> new AgentMandate(
                UUID.randomUUID(), TenantId.of("tr-01"), " ", "drv_1", "veh_1", MandateStatus.ACTIVE,
                Set.of("ev.charging.preauthorize"), 1000L, 2000L, 5000L, "TRY", Set.of("hubject"),
                NOW.plusSeconds(60), null, null, NOW, NOW))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("agentId");

        assertThatThrownBy(() -> new AgentMandate(
                UUID.randomUUID(), TenantId.of("tr-01"), "agent-1", "drv_1", "veh_1", MandateStatus.ACTIVE,
                Set.of("ev.charging.preauthorize"), 5000L, 3000L, 10000L, "TRY", Set.of("hubject"),
                NOW.plusSeconds(60), null, null, NOW, NOW))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("perTxCapMinor");

        assertThatThrownBy(() -> new AgentMandate(
                UUID.randomUUID(), TenantId.of("tr-01"), "agent-1", "drv_1", "veh_1", MandateStatus.ACTIVE,
                Set.of("ev.charging.preauthorize"), 1000L, 8000L, 5000L, "TRY", Set.of("hubject"),
                NOW.plusSeconds(60), null, null, NOW, NOW))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("dailyCapMinor");
    }
}

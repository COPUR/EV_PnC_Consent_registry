package com.evpnc.consent.registry.dataact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.catalogue.CanonicalCatalogueDefaults;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DataActSharePolicyTest {

    @Test
    void validatesPseudonymousCategoriesRejectsRawPiiAndTransitionsThroughHumanConfirmation() {
        assertThat(CanonicalCatalogueDefaults.canonicalPurposes())
                .containsKey("DATA_ACT_VEHICLE_CHARGING_SHARE");

        TenantId tenant = TenantId.of("tr-dataact-01");
        Instant now = Instant.parse("2026-12-12T12:00:00Z");

        assertThatThrownBy(() -> new DataActShare(
                UUID.randomUUID(), tenant, "drv_01", "veh_01", "third-party-analytics",
                "Analytics Co", "hubject", "DATA_ACT_VEHICLE_CHARGING_SHARE", UUID.randomUUID(), null,
                Set.of("VIN", "CHARGING_SESSION_DATA"), DataActShareStatus.PENDING_CONFIRMATION,
                false, null, null, null, null, now.plusSeconds(3600), now, now))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("VIN");

        DataActShare pending = new DataActShare(
                UUID.randomUUID(), tenant, "drv_01", "veh_01", "third-party-analytics",
                "Analytics Co", "hubject", "DATA_ACT_VEHICLE_CHARGING_SHARE", UUID.randomUUID(), null,
                Set.of("VEHICLE_TELEMETRY_SUMMARY", "CHARGING_SESSION_DATA"),
                DataActShareStatus.PENDING_CONFIRMATION, false, null, null, null, null,
                now.plusSeconds(3600), now, now);

        assertThat(pending.effectiveStatusAt(now)).isEqualTo(DataActShareStatus.PENDING_CONFIRMATION);
        assertThat(pending.isAccessibleAt(now)).isFalse();

        DataActShare confirmed = pending.confirmByHuman("drv_01", now.plusSeconds(10));
        assertThat(confirmed.effectiveStatusAt(now.plusSeconds(10))).isEqualTo(DataActShareStatus.ACTIVE);
        assertThat(confirmed.humanConfirmed()).isTrue();
        assertThat(confirmed.isAccessibleAt(now.plusSeconds(10))).isTrue();
        assertThat(confirmed.isAccessibleAt(now.plusSeconds(3601))).isFalse();

        DataActShare revoked = confirmed.revoke("driver_stopped_sharing", now.plusSeconds(20));
        assertThat(revoked.effectiveStatusAt(now.plusSeconds(20))).isEqualTo(DataActShareStatus.REVOKED);
        assertThat(revoked.isAccessibleAt(now.plusSeconds(20))).isFalse();
    }
}

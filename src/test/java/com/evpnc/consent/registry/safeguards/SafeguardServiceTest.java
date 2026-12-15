package com.evpnc.consent.registry.safeguards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.InMemoryCatalogueRepository;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SafeguardServiceTest {

    private static final TenantId TENANT = TenantId.of("tenant-sfg-unit");

    @Test
    void supportsKillSwitchFlagsBoundedInMemoryAlertsAndExpiredNotifyRejection() {
        Instant fixedNow = Instant.parse("2026-12-15T08:00:00Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);
        CatalogueService catalogueService = new CatalogueService(
                new InMemoryCatalogueRepository(), fixedClock);
        InMemorySafeguardRepository safeguardRepo = new InMemorySafeguardRepository();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        SafeguardService disabledService = new SafeguardService(
                safeguardRepo,
                catalogueService,
                fixedClock,
                Optional.empty(),
                Optional.of(new ObjectMapper()),
                Optional.empty(),
                Optional.of(meters),
                "ev.consent.safeguard-changed.v1",
                0,
                false,
                false,
                5,
                2,
                30,
                200);

        assertThatThrownBy(() -> disabledService.evaluateAlerts(TENANT, fixedNow, null))
                .isInstanceOf(DomainException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SAFEGUARD_ALERTS_DISABLED");

        assertThatThrownBy(() -> disabledService.notifyBoardFiling(
                        TENANT, "hubject", fixedNow, "REF-1", "k1"))
                .isInstanceOf(DomainException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SAFEGUARD_NOTIFY_DISABLED");

        SafeguardService activeService = new SafeguardService(
                safeguardRepo,
                catalogueService,
                fixedClock,
                Optional.empty(),
                Optional.of(new ObjectMapper()),
                Optional.empty(),
                Optional.of(meters),
                "ev.consent.safeguard-changed.v1",
                0,
                true,
                true,
                5,
                2,
                30,
                200);

        SafeguardRecord expired = new SafeguardRecord(
                UUID.randomUUID(),
                TENANT,
                "hubject",
                "DE",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "SCC-EXP",
                SafeguardStatus.ACTIVE,
                fixedNow.minus(40, ChronoUnit.DAYS),
                null,
                null,
                fixedNow.minus(40, ChronoUnit.DAYS),
                fixedNow.minus(1, ChronoUnit.DAYS),
                fixedNow.minus(1, ChronoUnit.DAYS),
                1);
        safeguardRepo.save(expired);

        SafeguardService.SafeguardAlertReport report = activeService.evaluateAlerts(
                TENANT, fixedNow, 10);
        assertThat(report.expiredCount()).isEqualTo(1);
        assertThat(report.overdueCount()).isZero();

        assertThatThrownBy(() -> activeService.notifyBoardFiling(
                        TENANT, "hubject", fixedNow, "REF-EXP", "k-exp"))
                .isInstanceOf(DomainException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SAFEGUARD_EXPIRED");

        assertThat(safeguardRepo.findByTenantBounded(TENANT, 1)).hasSize(1);
    }
}

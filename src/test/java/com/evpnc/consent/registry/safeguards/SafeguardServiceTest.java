package com.evpnc.consent.registry.safeguards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.InMemoryCatalogueRepository;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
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

    @Test
    void skipsWeekendsTurkishPublicHolidaysAndConfiguredExtraHolidays() {
        Instant signedBeforeApril23 = Instant.parse("2026-04-20T07:00:00Z"); // 10:00 Europe/Istanbul
        Instant expectedWithApril23Skipped = Instant.parse("2026-04-28T07:00:00Z");
        Instant actualDeadline = SafeguardRecord.addBusinessDays(signedBeforeApril23, 5);
        assertThat(actualDeadline).isEqualTo(expectedWithApril23Skipped);

        Set<LocalDate> movableHolidays = Set.of(LocalDate.of(2026, 4, 24));
        Instant expectedWithExtraHoliday = Instant.parse("2026-04-29T07:00:00Z");
        Instant actualWithExtra = SafeguardRecord.addBusinessDays(
                signedBeforeApril23, 5, movableHolidays);
        assertThat(actualWithExtra).isEqualTo(expectedWithExtraHoliday);

        Instant fixedNow = Instant.parse("2026-04-28T07:00:01Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);
        InMemorySafeguardRepository safeguardRepo = new InMemorySafeguardRepository();
        SafeguardService holidayService = new SafeguardService(
                safeguardRepo,
                new CatalogueService(new InMemoryCatalogueRepository(), fixedClock),
                fixedClock,
                Optional.empty(),
                Optional.of(new ObjectMapper()),
                Optional.empty(),
                Optional.empty(),
                "ev.consent.safeguard-changed.v1",
                0,
                true,
                true,
                5,
                2,
                30,
                200,
                "2026-04-24");
        safeguardRepo.save(new SafeguardRecord(
                UUID.randomUUID(),
                TENANT,
                "hubject",
                "DE",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "SCC-HOLIDAY",
                SafeguardStatus.ACTIVE,
                signedBeforeApril23,
                null,
                null,
                signedBeforeApril23,
                fixedNow.plus(90, ChronoUnit.DAYS),
                signedBeforeApril23,
                1));
        SafeguardService.SafeguardAlertReport report = holidayService.evaluateAlerts(TENANT, fixedNow, 10);
        assertThat(report.overdueCount()).isZero();
        assertThat(report.dueSoonCount()).isEqualTo(1);

        RoamingHub hub = new RoamingHub(TENANT, "hubject", "Hubject", "DE", true, fixedNow);
        SafeguardService.SafeguardAssessment assessment = holidayService.evaluateHubSafeguard(
                TENANT, hub, fixedNow);
        assertThat(assessment.isValid()).isTrue();
    }
}

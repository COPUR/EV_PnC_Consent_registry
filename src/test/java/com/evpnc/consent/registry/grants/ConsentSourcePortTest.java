package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.InMemoryCatalogueRepository;
import com.evpnc.consent.registry.notices.InMemoryNoticeRepository;
import com.evpnc.consent.registry.notices.NoticeService;
import com.evpnc.consent.registry.outbox.InMemoryOutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.propagation.InMemoryPropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationService;
import com.evpnc.consent.registry.receipts.InMemoryReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptService;
import com.evpnc.consent.registry.receipts.ReceiptSigningService;
import com.evpnc.consent.registry.safeguards.InMemorySafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.InMemoryTenantRepository;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantProperties;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ConsentSourcePortTest {

    private static final Instant NOW = Instant.parse("2026-12-13T01:00:00Z");
    private static final TenantId TENANT = TenantId.of("tr-cpo-01");
    private static final PrincipalContext ADMIN = new PrincipalContext(TENANT, "svc-bridge", PrincipalRole.ADMIN);
    private static final PrincipalContext DRIVER = new PrincipalContext(TENANT, "drv_conflict_1", PrincipalRole.DRIVER);

    private GrantService grantService;
    private InMemoryGrantRepository grantRepository;
    private InMemoryOutboxRepository outboxRepository;
    private ConsentSourceProperties properties;
    private RegistryConsentSourceAdapter adapter;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        TenantScopeService scopeService = new TenantScopeService(new InMemoryTenantRepository(),
                new TenantProperties(), clock);
        InMemoryCatalogueRepository catalogueRepo = new InMemoryCatalogueRepository();
        CatalogueService catalogueService = new CatalogueService(catalogueRepo, clock);
        SafeguardService safeguardService = new SafeguardService(
                new InMemorySafeguardRepository(), catalogueService, clock);
        ReceiptService receiptService = new ReceiptService(
                new InMemoryReceiptRepository(), new ReceiptSigningService(), clock);
        NoticeService noticeService = new NoticeService(
                new InMemoryNoticeRepository(catalogueRepo), catalogueService, scopeService, clock);
        PropagationService propagationService = new PropagationService(
                new InMemoryPropagationRepository(), scopeService, clock);
        grantRepository = new InMemoryGrantRepository();
        outboxRepository = new InMemoryOutboxRepository(clock);
        grantService = new GrantService(grantRepository, catalogueService, safeguardService,
                receiptService, noticeService, propagationService, scopeService, clock, Optional.empty(),
                Optional.of(outboxRepository), Optional.of(new ObjectMapper()), "ev.consent.grant-changed.v1",
                "ev.consent.grant-event-logged.v1", 0);
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                TENANT, "hubject", "DE", SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "SCC-2026-TR", SafeguardStatus.ACTIVE, NOW.minusSeconds(60), NOW,
                NOW.minusSeconds(60), NOW.plusSeconds(86400)));
        properties = new ConsentSourceProperties();
        adapter = new RegistryConsentSourceAdapter(grantService, grantRepository, properties);
    }

    @Test
    void appChannelDefaultWorksWhenOptionalEdevletBridgeIsDisabledAndBlocksDriverSpoofing() {
        assertThat(adapter.status().defaultSource()).isEqualTo(ConsentSource.MOBILE_APP);
        assertThat(adapter.status().edevletBridgeEnabled()).isFalse();

        ConsentSourcePort.IngestResult result = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-app-1", null, ConsentSourcePort.SourceAction.GRANT, null,
                "drv_guest_001", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-1"));
        assertThat(result.grant().source()).isEqualTo(ConsentSource.MOBILE_APP);
        assertThat(result.ingestedSource()).isEqualTo(ConsentSource.MOBILE_APP);
        assertThat(result.deduplicated()).isFalse();

        ConsentSourcePort.ConsentSourceCommand bridgeDisabled = new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-mcs-1", ConsentSource.EDEVLET_BRIDGE, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.EDEVLET_CONSENT_BRIDGE, "drv_guest_001", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-2");
        assertThatThrownBy(() -> adapter.ingest(bridgeDisabled))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("disabled");

        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, DRIVER, "evt-spoof-1", ConsentSource.EDEVLET_BRIDGE, ConsentSourcePort.SourceAction.GRANT,
                null, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-3")))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.FORBIDDEN);
    }

    @Test
    void sourceEventIdIsIdempotentMostRestrictiveFailClosedWithoutSplitBrainAndBridgeRegrantClears() {
        properties.setEdevletBridgeEnabled(true);

        ConsentSourcePort.ConsentSourceCommand appGrant = new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-app-10", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-10");
        ConsentSourcePort.IngestResult first = adapter.ingest(appGrant);
        ConsentSourcePort.IngestResult replay = adapter.ingest(appGrant);
        assertThat(replay.deduplicated()).isTrue();
        assertThat(replay.grant().grantId()).isEqualTo(first.grant().grantId());

        List<OutboxEvent> initialOutbox = outboxRepository.findEvents(TENANT.value(), List.of("consent-registry"),
                null, null, null, null, 50);
        assertThat(initialOutbox).hasSize(2);
        assertThat(initialOutbox).allSatisfy(ev -> assertThat(ev.payloadJson()).contains("\"source\":\"MOBILE_APP\""));

        // Altered categories on same sourceEventId must fail 409 conflict
        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-app-10", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID", "CONTRACT_ID"), "tr", null, null, null, null,
                NOW.plusSeconds(3600), "corr-10b")))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("different ConsentSource");

        // Upstream e-Devlet REVOKE on mobile grant keeps ingestedSource=EDEVLET_BRIDGE and revokes active grants
        ConsentSourcePort.IngestResult revResult = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-mcs-revoke-1", ConsentSource.EDEVLET_BRIDGE,
                ConsentSourcePort.SourceAction.REVOKE, CollectionMethod.EDEVLET_CONSENT_BRIDGE,
                "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                "tr", null, null, RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED, "revoked in MCS",
                null, "corr-11"));
        assertThat(revResult.ingestedSource()).isEqualTo(ConsentSource.EDEVLET_BRIDGE);
        assertThat(revResult.affectedGrants()).isEqualTo(1);

        // Repeat REVOKE with new sourceEventId counts 0 active grants affected
        ConsentSourcePort.IngestResult repeatRev = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-mcs-revoke-2", ConsentSource.EDEVLET_BRIDGE,
                ConsentSourcePort.SourceAction.REVOKE, CollectionMethod.EDEVLET_CONSENT_BRIDGE,
                "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                "tr", null, null, RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED, "revoked again",
                null, "corr-11b"));
        assertThat(repeatRev.affectedGrants()).isEqualTo(0);

        int outboxBeforeMobileAttempt = outboxRepository.findEvents(TENANT.value(), List.of("consent-registry"),
                null, null, null, null, 50).size();

        // Mobile GRANT while UPSTREAM_EDEVLET_REVOKED stands must fail closed with zero split-brain outbox writes
        ConsentSourcePort.IngestResult blockedMobile = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-app-11", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(7200), "corr-12"));
        assertThat(blockedMobile.mostRestrictiveApplied()).isTrue();
        assertThat(blockedMobile.affectedGrants()).isEqualTo(0);
        assertThat(blockedMobile.grant().status()).isEqualTo(GrantStatus.REVOKED);
        assertThat(outboxRepository.findEvents(TENANT.value(), List.of("consent-registry"),
                null, null, null, null, 50)).hasSize(outboxBeforeMobileAttempt);

        // EDEVLET_BRIDGE re-grant directly after revocation must restore ACTIVE immediately
        ConsentSourcePort.IngestResult bridgeGrant = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-mcs-new", ConsentSource.EDEVLET_BRIDGE,
                ConsentSourcePort.SourceAction.GRANT, null, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-13"));
        assertThat(bridgeGrant.grant().source()).isEqualTo(ConsentSource.EDEVLET_BRIDGE);
        assertThat(bridgeGrant.grant().collectionMethod()).isEqualTo(CollectionMethod.EDEVLET_CONSENT_BRIDGE);
        assertThat(grantService.findLatestGrantForEvaluation(
                TENANT, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC").get().status())
                .isEqualTo(GrantStatus.ACTIVE);

        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, " ", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                null, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC", null, null, null, null,
                null, null, null, null)))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("sourceEventId");

        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-missing-rev", ConsentSource.EDEVLET_BRIDGE,
                ConsentSourcePort.SourceAction.REVOKE, null, "drv_unknown", "hubject", "ROAMING_TOKEN_SYNC",
                null, null, null, null, null, null, null, null)))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("No consent grant");

        // BOLA/IDOR: DRIVER targeting another driverRef gets 403 even on missing tuple or upstream revoke
        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, DRIVER, "evt-idor-rev", ConsentSource.MOBILE_APP,
                ConsentSourcePort.SourceAction.REVOKE, null, "drv_other_victim", "hubject", "ROAMING_TOKEN_SYNC",
                null, null, null, null, null, null, null, null)))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.FORBIDDEN);

        // sourceEventId > 200 chars rejected before VARCHAR(255) scoped_key
        assertThatThrownBy(() -> adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "e".repeat(201), ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                null, "drv_conflict_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-len")))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.BAD_REQUEST);
    }

    @Test
    void evaluationAndReoptInRespectMostRestrictiveWinsAfterBridgeRegrantAndLocalRevoke() {
        properties.setEdevletBridgeEnabled(true);
        // 1. Mobile grant -> EDEVLET_BRIDGE revoke -> EDEVLET_BRIDGE re-grant ACTIVE
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-1", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-tl-1"));
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-2", ConsentSource.EDEVLET_BRIDGE, ConsentSourcePort.SourceAction.REVOKE,
                CollectionMethod.EDEVLET_CONSENT_BRIDGE, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED,
                "upstream revoked", null, "corr-tl-2"));
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-3", ConsentSource.EDEVLET_BRIDGE, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.EDEVLET_CONSENT_BRIDGE, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-tl-3"));

        // 2. Local MOBILE_APP revoke after bridge re-grant MUST evaluate as REVOKED (not older bridge ACTIVE)
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-4", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.REVOKE,
                CollectionMethod.IN_APP_EXPLICIT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, RevocationReasonCode.USER_WITHDREW_CONSENT,
                "local revoke", null, "corr-tl-4"));
        assertThat(grantService.findLatestGrantForEvaluation(
                TENANT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC").get().status())
                .isEqualTo(GrantStatus.REVOKED);

        // 3. Local MOBILE_APP re-opt-in MUST succeed (older superseded UPSTREAM_EDEVLET_REVOKED must not brick it)
        ConsentSourcePort.IngestResult reopt = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-5", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-tl-5"));
        assertThat(reopt.mostRestrictiveApplied()).isFalse();
        assertThat(reopt.grant().status()).isEqualTo(GrantStatus.ACTIVE);
        assertThat(grantService.findLatestGrantForEvaluation(
                TENANT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC").get().status())
                .isEqualTo(GrantStatus.ACTIVE);

        // 4. Local revoke followed by EDEVLET_BRIDGE revoke MUST persist UPSTREAM_EDEVLET_REVOKED fail-closed state
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-6", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.REVOKE,
                CollectionMethod.IN_APP_EXPLICIT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, RevocationReasonCode.USER_WITHDREW_CONSENT,
                "local revoke again", null, "corr-tl-6"));
        adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-7", ConsentSource.EDEVLET_BRIDGE, ConsentSourcePort.SourceAction.REVOKE,
                CollectionMethod.EDEVLET_CONSENT_BRIDGE, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED,
                "upstream also revoked", null, "corr-tl-7"));
        ConsentSourcePort.IngestResult blockedAfter = adapter.ingest(new ConsentSourcePort.ConsentSourceCommand(
                TENANT, ADMIN, "evt-tl-8", ConsentSource.MOBILE_APP, ConsentSourcePort.SourceAction.GRANT,
                CollectionMethod.IN_APP_EXPLICIT, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"), "tr", null, null, null, null, NOW.plusSeconds(3600), "corr-tl-8"));
        assertThat(blockedAfter.mostRestrictiveApplied()).isTrue();
        assertThat(blockedAfter.grant().status()).isEqualTo(GrantStatus.REVOKED);
        assertThat(blockedAfter.grant().revocationReason()).isEqualTo(RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED);

        // 5. Direct GrantService.createGrant cannot bypass source role check or UPSTREAM_EDEVLET_REVOKED
        PrincipalContext tlDriver = new PrincipalContext(TENANT, "drv_tl_1", PrincipalRole.DRIVER);
        assertThatThrownBy(() -> grantService.createGrant(new GrantService.CreateGrantCommand(
                TENANT, tlDriver, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                ConsentSource.EDEVLET_BRIDGE, CollectionMethod.EDEVLET_CONSENT_BRIDGE, "tr", null, null,
                NOW.plusSeconds(3600), "direct-spoof")))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.FORBIDDEN);
        assertThatThrownBy(() -> grantService.createGrant(new GrantService.CreateGrantCommand(
                TENANT, tlDriver, "drv_tl_1", "hubject", "ROAMING_TOKEN_SYNC", Set.of("OCPI_TOKEN_UID"),
                ConsentSource.MOBILE_APP, CollectionMethod.IN_APP_EXPLICIT, "tr", null, null,
                NOW.plusSeconds(3600), "direct-bypass")))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.CONFLICT);
    }
}

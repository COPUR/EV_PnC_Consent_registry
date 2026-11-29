package com.evpnc.consent.registry.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.InMemoryCatalogueRepository;
import com.evpnc.consent.registry.grants.CollectionMethod;
import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.InMemoryGrantRepository;
import com.evpnc.consent.registry.notices.InMemoryNoticeRepository;
import com.evpnc.consent.registry.notices.NoticeService;
import com.evpnc.consent.registry.propagation.InMemoryPropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationService;
import com.evpnc.consent.registry.receipts.InMemoryReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptService;
import com.evpnc.consent.registry.receipts.ReceiptSigningService;
import com.evpnc.consent.registry.safeguards.InMemorySafeguardRepository;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.tenancy.InMemoryTenantRepository;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantProperties;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DecisionServiceExpiryTest {

    private MutableClock clock;
    private SafeguardService safeguardService;
    private GrantService grantService;
    private DecisionService decisionService;
    private TenantId tenantId;
    private PrincipalContext servicePrincipal;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-17T10:00:00Z"));
        TenantScopeService tenantScopeService = new TenantScopeService(
                new InMemoryTenantRepository(),
                new TenantProperties(),
                clock);
        InMemoryCatalogueRepository catalogueRepository = new InMemoryCatalogueRepository();
        CatalogueService catalogueService = new CatalogueService(catalogueRepository, clock);
        safeguardService = new SafeguardService(
                new InMemorySafeguardRepository(),
                catalogueService,
                clock);
        ReceiptService receiptService = new ReceiptService(
                new InMemoryReceiptRepository(),
                new ReceiptSigningService(),
                clock);
        NoticeService noticeService = new NoticeService(
                new InMemoryNoticeRepository(catalogueRepository),
                catalogueService,
                tenantScopeService,
                clock);
        PropagationService propagationService = new PropagationService(
                new InMemoryPropagationRepository(),
                tenantScopeService,
                clock);
        grantService = new GrantService(
                new InMemoryGrantRepository(),
                catalogueService,
                safeguardService,
                receiptService,
                noticeService,
                propagationService,
                tenantScopeService,
                clock);
        decisionService = new DecisionService(
                grantService,
                catalogueService,
                safeguardService,
                new InMemoryDecisionAuditRepository(),
                tenantScopeService,
                clock);
        tenantId = TenantId.of("tr-emsp-clock-01");
        servicePrincipal = new PrincipalContext(tenantId, "service:tr-emsp-clock-01", PrincipalRole.EMSP_SERVICE);
    }

    @Test
    void capsTtlToRemainingGrantValidityAndDeniesOnceGrantExpires() {
        Instant base = clock.instant();
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId,
                "hubject",
                "DE",
                SafeguardMechanism.ADEQUACY_DECISION,
                "ADQ-2026-01",
                SafeguardStatus.ACTIVE,
                base.minusSeconds(60),
                base,
                base.minusSeconds(60),
                base.plusSeconds(3600)));

        grantService.createGrant(new GrantService.CreateGrantCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_001",
                "hubject",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                ConsentSource.MOBILE_APP,
                CollectionMethod.EXPLICIT_OPT_IN,
                "tr",
                null,
                null,
                base.plusSeconds(120),
                null));

        DecisionResult permitted = decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_001",
                "hubject",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                null,
                "corr-exp-1"));

        assertThat(permitted.outcome()).isEqualTo(DecisionOutcome.PERMIT);
        assertThat(permitted.ttlSeconds()).isEqualTo(120);

        clock.advance(Duration.ofSeconds(120));

        DecisionResult expired = decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_001",
                "hubject",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                null,
                "corr-exp-2"));

        assertThat(expired.outcome()).isEqualTo(DecisionOutcome.DENY);
        assertThat(expired.reasonCode()).isEqualTo(DecisionReasonCode.GRANT_EXPIRED);
        assertThat(expired.failClosed()).isTrue();
        assertThat(expired.ttlSeconds()).isZero();
    }

    @Test
    void deniesWithSafeguardExpiredOnceSafeguardExpires() {
        Instant base = clock.instant();
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId,
                "gireve",
                "FR",
                SafeguardMechanism.BINDING_CORPORATE_RULES,
                "BCR-2026-01",
                SafeguardStatus.ACTIVE,
                base.minusSeconds(60),
                base,
                base.minusSeconds(60),
                base.plusSeconds(300)));

        grantService.createGrant(new GrantService.CreateGrantCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_002",
                "gireve",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                ConsentSource.WEB_PORTAL,
                CollectionMethod.EXPLICIT_OPT_IN,
                "tr",
                null,
                null,
                base.plusSeconds(86400),
                null));

        clock.advance(Duration.ofSeconds(300));

        DecisionResult denied = decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_002",
                "gireve",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                null,
                "corr-sg-exp"));

        assertThat(denied.outcome()).isEqualTo(DecisionOutcome.DENY);
        assertThat(denied.reasonCode()).isEqualTo(DecisionReasonCode.SAFEGUARD_EXPIRED);
        assertThat(denied.failClosed()).isTrue();
    }

    @Test
    void deniesWhenKvkkStandardContractNotificationDeadlineElapses() {
        Instant base = clock.instant();
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId,
                "eclearing",
                "NL",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "SCC-2026-OVERDUE",
                SafeguardStatus.ACTIVE,
                base,
                null,
                base,
                base.plus(Duration.ofDays(365))));

        grantService.createGrant(new GrantService.CreateGrantCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_003",
                "eclearing",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                ConsentSource.MOBILE_APP,
                CollectionMethod.EXPLICIT_OPT_IN,
                "tr",
                null,
                null,
                base.plus(Duration.ofDays(30)),
                null));

        clock.advance(Duration.ofDays(8));

        DecisionResult denied = decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                tenantId,
                servicePrincipal,
                "drv_expiry_003",
                "eclearing",
                "ROAMING_TOKEN_SYNC",
                Set.of("OCPI_TOKEN_UID"),
                null,
                "corr-overdue"));

        assertThat(denied.outcome()).isEqualTo(DecisionOutcome.DENY);
        assertThat(denied.reasonCode()).isEqualTo(DecisionReasonCode.NO_VALID_SAFEGUARD);
        assertThat(denied.reasonDetail()).contains("SAFEGUARD_NOTIFICATION_OVERDUE");
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        private void advance(Duration delta) {
            current.updateAndGet(instant -> instant.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}

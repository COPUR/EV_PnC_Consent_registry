package com.evpnc.consent.registry.dashboard.application;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargerFreshness;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargerFreshnessListResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargerFreshnessSummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargingSession;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.ContractSummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.DashboardSummaryResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.DriverWalletCapsResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.InvoiceLoyaltySummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.JobOutcomesSummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.KpiMetric;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.OperationalMetricsResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.SessionSummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.TariffPlan;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.TelemetrySnapshot;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.TestHealthSummary;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.UpdateDriverWalletCapsRequest;
import com.evpnc.consent.registry.dashboard.application.WalletCapsRepositoryPort.IdempotentCapRecord;
import com.evpnc.consent.registry.dashboard.config.DashboardProperties;
import com.evpnc.consent.registry.dataact.DataActShare;
import com.evpnc.consent.registry.dataact.DataActShareStatus;
import com.evpnc.consent.registry.dataact.JdbcDataActShareRepository;
import com.evpnc.consent.registry.decision.DecisionAuditRecord;
import com.evpnc.consent.registry.decision.DecisionAuditRepository;
import com.evpnc.consent.registry.decision.DecisionOutcome;
import com.evpnc.consent.registry.decision.DecisionService;
import com.evpnc.consent.registry.eudi.EudiLegalBasis;
import com.evpnc.consent.registry.eudi.EudiPidBinding;
import com.evpnc.consent.registry.eudi.EudiPidBindingStatus;
import com.evpnc.consent.registry.eudi.JdbcEudiIdentityRepository;
import com.evpnc.consent.registry.grants.CollectionMethod;
import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.grants.RevocationReasonCode;
import com.evpnc.consent.registry.propagation.PropagationRepository;
import com.evpnc.consent.registry.propagation.PropagationStatus;
import com.evpnc.consent.registry.propagation.PropagationTask;
import com.evpnc.consent.registry.rights.RightType;
import com.evpnc.consent.registry.rights.RightsRepository;
import com.evpnc.consent.registry.rights.RightsRequest;
import com.evpnc.consent.registry.rights.RightsService;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Service;

/**
 * Computes tenant-isolated business KPIs (EV-KPI-01..05), live Data Act / EUDI counts,
 * operational telemetry, EVSE freshness, P1-23 test health, and durable driver wallet spend caps.
 */
@Service
public class DashboardReadModelService {

    public static final int CHARGER_FRESHNESS_THRESHOLD_SECONDS = 300;
    private static final String OWNER_BUSINESS_ARCHITECT = "business-architect";
    private static final BigDecimal MIN_CAP = new BigDecimal("1.0");
    private static final BigDecimal MAX_SESSION_CAP = new BigDecimal("50000.0");
    private static final BigDecimal MAX_MONTHLY_CAP = new BigDecimal("250000.0");
    private static final Set<String> VALID_CI_RESULTS = Set.of("PASS", "FAIL", "UNKNOWN");

    private final GrantRepository grantRepository;
    private final DecisionAuditRepository auditRepository;
    private final PropagationRepository propagationRepository;
    private final RightsRepository rightsRepository;
    private final JdbcDataActShareRepository dataActRepository;
    private final JdbcEudiIdentityRepository eudiRepository;
    private final WalletCapsRepositoryPort walletCapsRepository;
    private final CatalogueService catalogueService;
    private final SafeguardService safeguardService;
    private final GrantService grantService;
    private final DecisionService decisionService;
    private final RightsService rightsService;
    private final TenantScopeService tenantScopeService;
    private final TelemetrySnapshotPort telemetrySnapshotPort;
    private final DashboardProperties properties;
    private final Clock clock;

    private final ConcurrentMap<String, TenantSupplementalProjection> projections = new ConcurrentHashMap<>();

    public DashboardReadModelService(
            GrantRepository grantRepository,
            DecisionAuditRepository auditRepository,
            PropagationRepository propagationRepository,
            RightsRepository rightsRepository,
            JdbcDataActShareRepository dataActRepository,
            JdbcEudiIdentityRepository eudiRepository,
            WalletCapsRepositoryPort walletCapsRepository,
            CatalogueService catalogueService,
            SafeguardService safeguardService,
            GrantService grantService,
            DecisionService decisionService,
            RightsService rightsService,
            TenantScopeService tenantScopeService,
            TelemetrySnapshotPort telemetrySnapshotPort,
            DashboardProperties properties,
            Clock clock) {
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository must not be null");
        this.auditRepository = Objects.requireNonNull(auditRepository, "auditRepository must not be null");
        this.propagationRepository = Objects.requireNonNull(
                propagationRepository, "propagationRepository must not be null");
        this.rightsRepository = Objects.requireNonNull(rightsRepository, "rightsRepository must not be null");
        this.dataActRepository = Objects.requireNonNull(dataActRepository, "dataActRepository must not be null");
        this.eudiRepository = Objects.requireNonNull(eudiRepository, "eudiRepository must not be null");
        this.walletCapsRepository = Objects.requireNonNull(
                walletCapsRepository, "walletCapsRepository must not be null");
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService must not be null");
        this.safeguardService = Objects.requireNonNull(safeguardService, "safeguardService must not be null");
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.decisionService = Objects.requireNonNull(decisionService, "decisionService must not be null");
        this.rightsService = Objects.requireNonNull(rightsService, "rightsService must not be null");
        this.tenantScopeService = Objects.requireNonNull(tenantScopeService, "tenantScopeService must not be null");
        this.telemetrySnapshotPort = Objects.requireNonNull(
                telemetrySnapshotPort, "telemetrySnapshotPort must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @PostConstruct
    void initDryRunFixtures() {
        if (properties.isDryRunSeed()) {
            seedDryRunTenant(TenantId.of(properties.getDryRunTenantId()));
        }
    }

    public void seedDryRunTenant(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        tenantScopeService.registerTenant(tenantId, "EV PnC Dry-Run Sandbox Tenant");
        Instant now = clock.instant();
        PrincipalContext admin = new PrincipalContext(tenantId, "dryrun-seeder", PrincipalRole.ADMIN);

        for (String hubId : List.of("hubject", "gireve", "eclearing", "tr-bilateral")) {
            catalogueService.registerHub(tenantId, hubId, hubId.toUpperCase(Locale.ROOT) + " Hub", "EU", true);
            safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                    tenantId, hubId, null, SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                    "SCC-DRYRUN-" + hubId.toUpperCase(Locale.ROOT), SafeguardStatus.ACTIVE,
                    now.minusSeconds(7200), now.minusSeconds(3600),
                    now.minusSeconds(7200), now.plusSeconds(86400 * 90L)));
        }

        List<ConsentGrant> grants = grantRepository.findByTenant(tenantId);
        if (grants.isEmpty()) {
            List<ConsentGrant> createdGrants = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                String driverRef = String.format("drv_pnc_%03d", i);
                String hubId = (i % 2 == 0) ? "tr-bilateral" : "hubject";
                ConsentGrant created = grantService.createGrant(new GrantService.CreateGrantCommand(
                        tenantId, admin, driverRef, hubId, "ROAMING_TOKEN_SYNC",
                        Set.of("OCPI_TOKEN_UID", "CONTRACT_ID"), ConsentSource.MOBILE_APP,
                        CollectionMethod.EXPLICIT_OPT_IN, "en", "v1.0.0", null,
                        now.plusSeconds(86400 * 30L), "seed-grant-" + tenantId.value() + "-" + i)).grant();
                createdGrants.add(created);
            }
            ConsentGrant toRevoke = createdGrants.getLast();
            grantService.revokeGrant(new GrantService.RevokeGrantCommand(
                    tenantId, admin, toRevoke.grantId(), RevocationReasonCode.USER_WITHDREW_CONSENT,
                    "DATA_SUBJECT", "Dry-run EU Data Act third-party revocation check",
                    "seed-revoke-" + tenantId.value(), "corr-dryrun-revoke-01"));
            grants = createdGrants;
        }

        if (auditRepository.findByTenant(tenantId).isEmpty()) {
            for (int i = 0; i < 18; i++) {
                int driverIdx = (i % 9) + 1;
                String driverRef = String.format("drv_pnc_%03d", driverIdx);
                String hubId = (driverIdx % 2 == 0) ? "tr-bilateral" : "hubject";
                decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                        tenantId, admin, driverRef, hubId, "ROAMING_TOKEN_SYNC",
                        Set.of("OCPI_TOKEN_UID"), "veh_pnc_" + driverIdx, "corr-dryrun-permit-" + i));
            }
            decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                    tenantId, admin, "drv_pnc_010", "tr-bilateral", "ROAMING_TOKEN_SYNC",
                    Set.of("OCPI_TOKEN_UID"), "veh_pnc_10", "corr-dryrun-deny-revoked"));
            decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                    tenantId, admin, "drv_pnc_unconsented", "hubject", "ROAMING_TOKEN_SYNC",
                    Set.of("OCPI_TOKEN_UID"), "veh_pnc_cap", "corr-dryrun-deny-cap"));
        }

        if (rightsRepository.findByTenant(tenantId).isEmpty()) {
            rightsService.submitRequest(new RightsService.SubmitRightsRequestCommand(
                    tenantId, admin, "drv_pnc_003", RightType.ACCESS, Set.of(),
                    "Driver requested ISO/IEC TS 27560 data export summary", "en",
                    ConsentSource.MOBILE_APP, "seed-rights-01"));
        }

        if (dataActRepository.findShares(tenantId, null).isEmpty() && !grants.isEmpty()) {
            UUID anchorGrantId = grants.getFirst().grantId();
            for (int i = 1; i <= 3; i++) {
                dataActRepository.saveShare(new DataActShare(
                        UUID.randomUUID(), tenantId, "drv_pnc_00" + i, "veh_pnc_" + i,
                        "rcpt-ev-analytics-" + i, "EV Analytics " + i, "hubject",
                        "DATA_ACT_VEHICLE_CHARGING_SHARE", anchorGrantId, null,
                        Set.of("CHARGING_SESSION_DATA", "BATTERY_STATE_OF_CHARGE"),
                        DataActShareStatus.ACTIVE, true, "drv_pnc_00" + i, now,
                        null, null, now.plusSeconds(86400 * 30L), now, now));
            }
        }

        if (eudiRepository.findBindings(tenantId, null).isEmpty()) {
            eudiRepository.saveBinding(new EudiPidBinding(
                    UUID.randomUUID(), tenantId, "drv_pnc_001", "AE-XBK-0091",
                    "tr-nvi-pid-01", "sha256-seed-pid-hash-001", "jwk-thumbprint-seed-001",
                    "HIGH", EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING,
                    EudiPidBindingStatus.BOUND, null, null, null, null, now, now));
        }

        seedWalletCapsIfAbsent(tenantId, "wallet-ae-xbk-0091", "drv_pnc_001", "AE-XBK-0091",
                new BigDecimal("150.00"), new BigDecimal("1200.00"), true, now);
        seedWalletCapsIfAbsent(tenantId, "wallet-tr-evp-0042", "drv_pnc_002", "TR-EVP-0042",
                new BigDecimal("220.00"), new BigDecimal("1800.00"), false, now);

        projections.put(tenantId.value(), buildDefaultDryRunProjection(now));
    }

    public OperationalMetricsResponse getOperationalMetrics(TenantId tenantId, PrincipalContext principal) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        requireOperatorRole(principal, tenantId, "Operational metrics require operator or DPO role");
        TelemetrySnapshot http = telemetrySnapshotPort.snapshot();
        List<PropagationTask> tasks = propagationRepository.findByTenant(tenantId);
        List<RightsRequest> rights = rightsRepository.findByTenant(tenantId);

        int queueDepth = 0;
        int dlqCount = 0;
        int succeeded = 0;
        int retrying = 0;
        for (PropagationTask task : tasks) {
            if (task.status() == PropagationStatus.PENDING || task.status() == PropagationStatus.FAILED_RETRYABLE) {
                queueDepth++;
            }
            if (task.status() == PropagationStatus.FAILED_RETRYABLE) {
                retrying++;
            } else if (task.status() == PropagationStatus.DELIVERED) {
                succeeded++;
            } else if (task.status() == PropagationStatus.DEAD_LETTER) {
                dlqCount++;
            }
        }
        int openRights = (int) rights.stream().filter(req -> !req.isClosed()).count();
        int outboxDepth = queueDepth + openRights;
        int authSucceeded = (int) auditRepository.findByTenant(tenantId).stream()
                .filter(rec -> rec.outcome() == DecisionOutcome.PERMIT)
                .count();

        return new OperationalMetricsResponse(
                http.availabilityPct(), http.latencyP95Ms(), http.latencyP99Ms(), http.errorRatePct(),
                http.totalRequests(), http.failedRequests(), queueDepth, dlqCount, outboxDepth,
                new JobOutcomesSummary(succeeded + authSucceeded, retrying, dlqCount, properties.isDryRunMode()),
                clock.instant());
    }

    public DashboardSummaryResponse getDashboardSummary(TenantId tenantId, PrincipalContext principal) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        Instant now = clock.instant();
        List<ConsentGrant> grants = grantRepository.findByTenant(tenantId);
        int activeGrants = (int) grants.stream()
                .filter(grant -> grant.effectiveStatusAt(now) == GrantStatus.ACTIVE).count();
        int revokedGrants = (int) grants.stream()
                .filter(grant -> grant.effectiveStatusAt(now) == GrantStatus.REVOKED).count();
        int totalGrants = activeGrants + revokedGrants;
        double revocationRatePct = totalGrants == 0
                ? 0.0d : roundOneDecimal(100.0d * revokedGrants / (double) totalGrants);

        List<DecisionAuditRecord> audit = auditRepository.findByTenant(tenantId);
        int permitted = (int) audit.stream().filter(r -> r.outcome() == DecisionOutcome.PERMIT).count();
        int denied = (int) audit.stream().filter(r -> r.outcome() == DecisionOutcome.DENY).count();
        int totalAuths = permitted + denied;
        double authSuccessPct = totalAuths == 0
                ? 100.0d : roundOneDecimal(100.0d * permitted / (double) totalAuths);

        int liveDataActCount = (int) dataActRepository.findShares(tenantId, null).stream()
                .filter(s -> s.effectiveStatusAt(now) == DataActShareStatus.ACTIVE).count();
        int liveEudiCount = (int) eudiRepository.findBindings(tenantId, null).stream()
                .filter(b -> b.status() == EudiPidBindingStatus.BOUND).count();

        TenantSupplementalProjection projection = projections.getOrDefault(tenantId.value(), emptyProjection());

        ContractSummary contractSummary = new ContractSummary(
                walletCapsRepository.countByTenant(tenantId), activeGrants, revokedGrants,
                liveDataActCount, liveEudiCount, revocationRatePct);

        boolean driverCaller = principal.role() == PrincipalRole.DRIVER;
        List<ChargingSession> visibleSessions = driverCaller
                ? projection.sessions().stream()
                        .filter(s -> s.driverRef().equals(principal.principalId()))
                        .toList()
                : projection.sessions();

        SessionSummary sessionSummary = new SessionSummary(
                authSuccessPct, permitted, denied,
                visibleSessions.size(), projection.cdrsCount24h(), projection.cdrCaptureMatchPct());

        ChargerFreshnessListResponse freshnessList = computeChargerFreshness(tenantId);
        ChargerFreshnessSummary freshnessSummary = new ChargerFreshnessSummary(
                freshnessList.totalChargers(), freshnessList.freshChargers(),
                freshnessList.staleChargers(), freshnessList.freshnessPct(), freshnessList.thresholdSeconds());

        List<KpiMetric> kpis = buildBusinessKpis(
                contractSummary, sessionSummary, freshnessSummary, projection.invoiceLoyaltySummary(), now);

        TestHealthSummary testHealth = new TestHealthSummary(
                normalizeCiResult(properties.getLastCiResult()),
                properties.getMeasuredCoveragePct(),
                properties.getUnitTestsCount(),
                properties.getIntegrationTestsCount(),
                properties.getRegressionTestsCount(),
                driverCaller ? List.of() : properties.getFlakyTests(),
                OWNER_BUSINESS_ARCHITECT);

        return new DashboardSummaryResponse(
                tenantId.value(), properties.isDryRunMode(), properties.isPublishingEnabled(), now,
                kpis, contractSummary, sessionSummary, visibleSessions, projection.tariffs(),
                freshnessSummary, projection.invoiceLoyaltySummary(), testHealth);
    }

    public ChargerFreshnessListResponse getChargerFreshness(TenantId tenantId, PrincipalContext principal) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        requireOperatorRole(principal, tenantId, "Charger freshness telemetry requires operator or DPO role");
        return computeChargerFreshness(tenantId);
    }

    public DriverWalletCapsResponse getWalletCaps(
            TenantId tenantId, PrincipalContext principal, String walletId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String normalizedWalletId = requireNonBlankWalletId(walletId);
        Optional<DriverWalletCapsResponse> existingOpt = walletCapsRepository.findById(tenantId, normalizedWalletId);
        if (existingOpt.isEmpty()) {
            throw new DomainException(ErrorKind.NOT_FOUND, "WALLET_CAPS_NOT_FOUND",
                    "No PnC contract wallet cap profile found for walletId: " + normalizedWalletId);
        }
        DriverWalletCapsResponse existing = existingOpt.get();
        tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());
        return existing;
    }

    public DriverWalletCapsResponse updateWalletCaps(
            TenantId tenantId, PrincipalContext principal, String walletId,
            UpdateDriverWalletCapsRequest request, String idempotencyKey) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        if (request == null || request.perSessionCapAed() == null || request.monthlyCapAed() == null
                || request.autoChargeEnabled() == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "WALLET_CAP_PAYLOAD_INVALID",
                    "perSessionCapAed, monthlyCapAed, and autoChargeEnabled are required");
        }
        String normalizedWalletId = requireNonBlankWalletId(walletId);
        BigDecimal perSession = request.perSessionCapAed().setScale(2, RoundingMode.HALF_UP);
        BigDecimal monthly = request.monthlyCapAed().setScale(2, RoundingMode.HALF_UP);
        if (perSession.compareTo(MIN_CAP) < 0 || perSession.compareTo(MAX_SESSION_CAP) > 0
                || monthly.compareTo(MIN_CAP) < 0 || monthly.compareTo(MAX_MONTHLY_CAP) > 0
                || perSession.compareTo(monthly) > 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "WALLET_CAP_LIMIT_INVALID",
                    "perSessionCapAed (1..50000) must not exceed monthlyCapAed (1..250000)");
        }

        String trimmedKey = idempotencyKey == null ? "" : idempotencyKey.trim();
        if (trimmedKey.length() < 4 || trimmedKey.length() > 128) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_INVALID",
                    "Idempotency-Key header is required (4..128 non-blank characters)");
        }

        return walletCapsRepository.inWalletCapsLock(tenantId, () -> {
            Optional<DriverWalletCapsResponse> existingOpt = walletCapsRepository.findById(
                    tenantId, normalizedWalletId);
            if (existingOpt.isEmpty()) {
                throw new DomainException(ErrorKind.NOT_FOUND, "WALLET_CAPS_NOT_FOUND",
                        "No PnC contract wallet cap profile found for walletId: " + normalizedWalletId);
            }
            DriverWalletCapsResponse existing = existingOpt.get();
            tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());

            String fingerprint = perSession.toPlainString() + "|" + monthly.toPlainString()
                    + "|" + request.autoChargeEnabled();
            Optional<IdempotentCapRecord> prior = walletCapsRepository.findIdempotency(
                    tenantId, normalizedWalletId, trimmedKey);
            if (prior.isPresent()) {
                if (!prior.get().fingerprint().equals(fingerprint)) {
                    throw new DomainException(ErrorKind.CONFLICT, "WALLET_CAP_IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key reused with different spend cap payload");
                }
                return prior.get().response();
            }

            DriverWalletCapsResponse updated = new DriverWalletCapsResponse(
                    existing.walletId(), existing.tenantId(), existing.driverRef(), existing.emaId(),
                    existing.currency(), perSession, monthly, request.autoChargeEnabled(),
                    existing.version() + 1, clock.instant());
            walletCapsRepository.saveWalletCaps(tenantId, updated);
            walletCapsRepository.saveIdempotency(tenantId, normalizedWalletId, trimmedKey, fingerprint, updated);
            return updated;
        });
    }

    private ChargerFreshnessListResponse computeChargerFreshness(TenantId tenantId) {
        TenantSupplementalProjection projection = projections.getOrDefault(tenantId.value(), emptyProjection());
        List<ChargerFreshness> items = projection.chargers();
        int fresh = (int) items.stream()
                .filter(c -> c.freshnessAgeSec() <= CHARGER_FRESHNESS_THRESHOLD_SECONDS).count();
        int stale = items.size() - fresh;
        double freshnessPct = items.isEmpty() ? 100.0d : roundOneDecimal(100.0d * fresh / (double) items.size());
        return new ChargerFreshnessListResponse(
                tenantId.value(), CHARGER_FRESHNESS_THRESHOLD_SECONDS, items.size(),
                fresh, stale, freshnessPct, items);
    }

    private void requireOperatorRole(PrincipalContext principal, TenantId tenantId, String message) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(ErrorKind.FORBIDDEN, "ROLE_NOT_AUTHORIZED", message);
        }
    }

    private static String normalizeCiResult(String raw) {
        String normalized = raw == null ? "UNKNOWN" : raw.trim().toUpperCase(Locale.ROOT);
        return VALID_CI_RESULTS.contains(normalized) ? normalized : "UNKNOWN";
    }

    private List<KpiMetric> buildBusinessKpis(
            ContractSummary contracts, SessionSummary sessions,
            ChargerFreshnessSummary freshness, InvoiceLoyaltySummary loyalty, Instant now) {
        boolean dryRun = properties.isDryRunMode();
        List<KpiMetric> list = new ArrayList<>(5);
        list.add(new KpiMetric("EV-KPI-01", "Active Contracts, Consents & EUDI Bindings",
                contracts.activeGrantsCount() + " grants · " + contracts.activeContractsCount() + " wallets · "
                        + contracts.dataActConsentsCount() + " DataAct · "
                        + contracts.eudiPidBindingsCount() + " EUDI (" + contracts.revocationRatePct() + "% rev)",
                contracts.activeGrantsCount(), "grants", 0.0d,
                "Revocation propagation <= 5s (100% fail-closed)",
                contracts.activeGrantsCount() > 0 ? "OK" : "WARN",
                "ACTIVE contract wallets, consent grants, EU Data Act grants, and EUDI PID bindings + revocation %",
                "GET /api/v1/grants & GET /api/v1/dashboard/summary",
                OWNER_BUSINESS_ARCHITECT, now, dryRun));
        list.add(new KpiMetric("EV-KPI-02", "PnC Authorisation Success Rate (EV-J1..J4)",
                sessions.authSuccessRatePct() + "%", sessions.authSuccessRatePct(), "%", 0.0d,
                ">= 98.5% (excl. revoked/cap) | Alert < 96.0%",
                sessions.authSuccessRatePct() >= 96.0d ? "OK" : "WARN",
                "(authorisedSessions / totalAuthAttempts) * 100 across consent PDP evaluations",
                "POST /api/v1/decisions/evaluate & GET /api/v1/dashboard/summary",
                OWNER_BUSINESS_ARCHITECT, now, dryRun));
        list.add(new KpiMetric("EV-KPI-03", "Charging Sessions & Validated CDRs",
                sessions.sessionsCount24h() + " sess · " + sessions.cdrsCount24h() + " CDRs",
                sessions.sessionsCount24h(), "sessions", 4.2d,
                "100% CDR-to-capture match | Alert unbilled > 15m",
                sessions.cdrCaptureMatchPct() >= 99.0d ? "OK" : "WARN",
                "Active/completed PnC charging sessions, validated CDRs, and captured vs pre-authed reconciliation",
                "GET /api/v1/dashboard/summary", OWNER_BUSINESS_ARCHITECT, now, dryRun));
        list.add(new KpiMetric("EV-KPI-04", "Charger Freshness & Telemetry Coverage",
                freshness.freshnessPct() + "% (" + freshness.freshChargers() + "/" + freshness.totalChargers() + ")",
                freshness.freshnessPct(), "%", 1.1d,
                ">= 97.0% within <= 300s | Warn < 95%, Crit < 90%",
                freshness.freshnessPct() >= 97.0d ? "OK" : (freshness.freshnessPct() >= 90.0d ? "WARN" : "DANGER"),
                "Percentage of registered EVSE chargers whose heartbeat age <= 300s",
                "GET /api/v1/telemetry/chargers/freshness & GET /api/v1/dashboard/summary",
                OWNER_BUSINESS_ARCHITECT, now, dryRun));
        list.add(new KpiMetric("EV-KPI-05", "Invoice & Loyalty Opt-In Throughput",
                loyalty.invoicesCount24h() + " invoices · " + loyalty.loyaltyPointsRedeemed24h() + " pts",
                loyalty.invoicesCount24h(), "invoices", 2.5d,
                "Invoice accuracy >= 99.9% | 0 redeem without opt-in",
                loyalty.invoiceAccuracyPct() >= 99.9d ? "OK" : "WARN",
                "Issued CDR invoices, accuracy %, loyalty opt-in drivers, and blocked unconsented redemptions",
                "GET /api/v1/dashboard/summary", OWNER_BUSINESS_ARCHITECT, now, dryRun));
        return List.copyOf(list);
    }

    private void seedWalletCapsIfAbsent(
            TenantId tenantId, String walletId, String driverRef, String emaId,
            BigDecimal perSession, BigDecimal monthly, boolean autoCharge, Instant now) {
        walletCapsRepository.seedIfAbsent(tenantId,
                new DriverWalletCapsResponse(walletId, tenantId.value(), driverRef, emaId, "AED",
                        perSession, monthly, autoCharge, 1, now));
    }

    private static String requireNonBlankWalletId(String walletId) {
        if (walletId == null || walletId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "WALLET_ID_MISSING", "walletId must not be blank");
        }
        return walletId.trim();
    }

    private static TenantSupplementalProjection buildDefaultDryRunProjection(Instant now) {
        List<ChargingSession> sessions = new ArrayList<>();
        String[] evses = {"DXB-09", "AUH-04", "IST-01", "ANK-07", "IZM-03", "DXB-12"};
        String[] hubs = {"hubject", "tr-bilateral", "gireve", "tr-bilateral", "eclearing", "hubject"};
        for (int i = 0; i < 12; i++) {
            String evseId = evses[i % evses.length];
            double tariff = (i % 2 == 0) ? 1.20d : 0.95d;
            double kwh = roundTwoDecimals(18.5d + (i * 3.1d));
            String cdrStatus = i < 10 ? "BILLED" : "IN_PROGRESS";
            sessions.add(new ChargingSession("s_" + (812 + i), evseId,
                    String.format("drv_pnc_%03d", (i % 9) + 1), hubs[i % hubs.length],
                    kwh, tariff, roundTwoDecimals(kwh * tariff), cdrStatus,
                    now.minusSeconds(3600L - (i * 240L))));
        }

        List<TariffPlan> tariffs = List.of(
                new TariffPlan("tf-ae-fast", "cpo-dubai-dc", "hubject", 1.20d, 2.50d, "AED", now.minusSeconds(86400)),
                new TariffPlan("tf-tr-roam", "cpo-anatolia", "tr-bilateral", 0.95d, 0.00d, "AED",
                        now.minusSeconds(86400)),
                new TariffPlan("tf-eu-hpc", "cpo-ionity", "gireve", 1.45d, 3.00d, "AED", now.minusSeconds(86400)),
                new TariffPlan("tf-nl-city", "cpo-benelux", "eclearing", 1.05d, 1.50d, "AED",
                        now.minusSeconds(86400)));

        List<ChargerFreshness> chargers = new ArrayList<>(50);
        for (int i = 1; i <= 50; i++) {
            boolean stale = (i == 50);
            int ageSec = stale ? 640 : (15 + (i * 2));
            String evseId = stale ? "AUH-14" : String.format("EVSE-%03d", i);
            String cpoId = (i % 2 == 0) ? "cpo-dubai-dc" : "cpo-anatolia";
            double tariff = (i % 2 == 0) ? 1.20d : 0.95d;
            chargers.add(new ChargerFreshness(evseId, cpoId, tariff, now.minusSeconds(ageSec),
                    ageSec, stale ? "STALE" : "FRESH"));
        }

        return new TenantSupplementalProjection(
                10, 100.0d, sessions, tariffs, chargers,
                new InvoiceLoyaltySummary(8, 100.0d, 4, 48200, 2));
    }

    private static TenantSupplementalProjection emptyProjection() {
        return new TenantSupplementalProjection(
                0, 100.0d, List.of(), List.of(), List.of(),
                new InvoiceLoyaltySummary(0, 100.0d, 0, 0, 0));
    }

    private static double roundOneDecimal(double value) {
        return Math.round(value * 10.0d) / 10.0d;
    }

    private static double roundTwoDecimals(double value) {
        return Math.round(value * 100.0d) / 100.0d;
    }

    private record TenantSupplementalProjection(
            int cdrsCount24h,
            double cdrCaptureMatchPct,
            List<ChargingSession> sessions,
            List<TariffPlan> tariffs,
            List<ChargerFreshness> chargers,
            InvoiceLoyaltySummary invoiceLoyaltySummary) {
    }
}

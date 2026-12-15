package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.audit.AuditTrailService;
import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.notices.ConsentNotice;
import com.evpnc.consent.registry.notices.NoticeService;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardRecord;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Fail-closed Policy Decision Point evaluating consent grants, expiry, and KVKK safeguards
 * (RC-GATE-001, RC-GATE-003).
 */
@Service
public class DecisionService {

    public static final String POLICY_VERSION = "v1.0.0";
    private static final int MAX_CACHE_TTL_SECONDS = 900;

    private final GrantService grantService;
    private final CatalogueService catalogueService;
    private final SafeguardService safeguardService;
    private final DecisionAuditRepository auditRepository;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final NoticeService noticeService;
    private final AuditTrailService auditTrailService;
    private final boolean blockEvaluationOnMaterialNotice;

    public DecisionService(
            GrantService grantService,
            CatalogueService catalogueService,
            SafeguardService safeguardService,
            DecisionAuditRepository auditRepository,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this(grantService, catalogueService, safeguardService, auditRepository, tenantScopeService, clock,
                Optional.empty(), Optional.empty(), false);
    }

    public DecisionService(
            GrantService grantService,
            CatalogueService catalogueService,
            SafeguardService safeguardService,
            DecisionAuditRepository auditRepository,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<NoticeService> noticeService,
            boolean blockEvaluationOnMaterialNotice) {
        this(grantService, catalogueService, safeguardService, auditRepository, tenantScopeService, clock,
                noticeService, Optional.empty(), blockEvaluationOnMaterialNotice);
    }

    @Autowired
    public DecisionService(
            GrantService grantService,
            CatalogueService catalogueService,
            SafeguardService safeguardService,
            DecisionAuditRepository auditRepository,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<NoticeService> noticeService,
            Optional<AuditTrailService> auditTrailService,
            @Value("${registry.rights.block-evaluation-on-material-notice:true}")
            boolean blockEvaluationOnMaterialNotice) {
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService must not be null");
        this.safeguardService = Objects.requireNonNull(safeguardService, "safeguardService must not be null");
        this.auditRepository = Objects.requireNonNull(auditRepository, "auditRepository must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.noticeService = Objects.requireNonNull(noticeService, "noticeService must not be null").orElse(null);
        this.auditTrailService = auditTrailService != null ? auditTrailService.orElse(null) : null;
        this.blockEvaluationOnMaterialNotice = blockEvaluationOnMaterialNotice;
    }

    public DecisionResult evaluate(EvaluateDecisionCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        tenantScopeService.assertPrincipalCanActForDriver(command.principal(), command.driverRef());
        if (command.hubId() == null || command.hubId().isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        if (command.purposeCode() == null || command.purposeCode().isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_CODE_MISSING",
                    "purposeCode must not be blank");
        }

        Set<String> requestedCategories = normalizeCategories(command.requestedDataCategories());
        String driverRef = command.driverRef().trim();
        String hubId = command.hubId().trim().toLowerCase(Locale.ROOT);
        String purposeCode = command.purposeCode().trim().toUpperCase(Locale.ROOT);
        String correlationId = (command.correlationId() == null || command.correlationId().isBlank())
                ? UUID.randomUUID().toString()
                : command.correlationId().trim();

        Instant now = clock.instant();
        DecisionResult result = computeDecision(
                command.tenantId(),
                driverRef,
                hubId,
                purposeCode,
                requestedCategories,
                correlationId,
                now);
        auditRepository.append(command.tenantId(), result);
        if (auditTrailService != null) {
            auditTrailService.recordLifecycleEvent(
                    command.tenantId(),
                    result.decisionId(),
                    "DECISION_EVALUATED",
                    "DECISION",
                    result.decisionId().toString(),
                    command.principal(),
                    driverRef,
                    result.evaluatedAt(),
                    result.outcome().name(),
                    result.hubId() + "|" + result.purposeCode() + "|" + result.reasonCode().name(),
                    result.correlationId());
        }
        return result;
    }

    public List<DecisionAuditRecord> listAuditRecords(TenantId tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return auditRepository.findByTenant(tenantId);
    }

    private DecisionResult computeDecision(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> requestedCategories,
            String correlationId,
            Instant now) {
        Optional<RoamingHub> maybeHub = catalogueService.findHub(tenantId, hubId);
        if (maybeHub.isEmpty() || !maybeHub.get().active()) {
            return deny(
                    tenantId,
                    driverRef,
                    hubId,
                    purposeCode,
                    requestedCategories,
                    DecisionReasonCode.NO_VALID_SAFEGUARD,
                    "Roaming hub not found or inactive: " + hubId,
                    null,
                    null,
                    correlationId,
                    now);
        }
        RoamingHub hub = maybeHub.get();

        Optional<ConsentPurpose> maybePurpose = catalogueService.findPurpose(tenantId, purposeCode);
        if (maybePurpose.isEmpty() || !maybePurpose.get().active()) {
            return deny(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purposeCode,
                    requestedCategories,
                    DecisionReasonCode.PURPOSE_NOT_CONSENTED,
                    "Consent purpose not found or inactive: " + purposeCode,
                    null,
                    null,
                    correlationId,
                    now);
        }
        ConsentPurpose purpose = maybePurpose.get();

        Optional<ConsentGrant> maybeGrant = grantService.findLatestGrantForEvaluation(
                tenantId,
                driverRef,
                hub.hubId(),
                purpose.purposeCode());
        if (maybeGrant.isEmpty()) {
            boolean hasOtherPurpose = grantService.hasActiveGrantForOtherPurpose(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purpose.purposeCode(),
                    now);
            DecisionReasonCode reasonCode = hasOtherPurpose
                    ? DecisionReasonCode.PURPOSE_NOT_CONSENTED
                    : DecisionReasonCode.NO_ACTIVE_GRANT;
            String detail = hasOtherPurpose
                    ? "Driver has no consent grant for purpose: " + purpose.purposeCode()
                    : "No active consent grant for driver, hub, and purpose";
            return deny(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purpose.purposeCode(),
                    effectiveCategories(requestedCategories, purpose.dataCategories()),
                    reasonCode,
                    detail,
                    null,
                    null,
                    correlationId,
                    now);
        }

        ConsentGrant grant = maybeGrant.get();
        Set<String> evaluatedCategories = effectiveCategories(requestedCategories, grant.dataCategories());

        if (grant.status() == GrantStatus.REVOKED) {
            return deny(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purpose.purposeCode(),
                    evaluatedCategories,
                    DecisionReasonCode.GRANT_REVOKED,
                    "Consent grant was revoked at " + grant.revokedAt(),
                    grant.grantId(),
                    grant.safeguardId(),
                    correlationId,
                    now);
        }

        if (grant.isExpiredAt(now)) {
            return deny(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purpose.purposeCode(),
                    evaluatedCategories,
                    DecisionReasonCode.GRANT_EXPIRED,
                    "Consent grant expired at " + grant.expiresAt(),
                    grant.grantId(),
                    grant.safeguardId(),
                    correlationId,
                    now);
        }

        if (blockEvaluationOnMaterialNotice && noticeService != null) {
            Optional<ConsentNotice> activeNotice = noticeService.findActiveNotice(
                    tenantId, purpose.purposeCode(), grant.language());
            if (activeNotice.isPresent()) {
                ConsentNotice notice = activeNotice.get();
                if (notice.materialChange()
                        && (!grant.noticeVersion().equals(notice.noticeVersion())
                                || !grant.noticeContentHash().equals(notice.contentHash()))) {
                    return deny(
                            tenantId,
                            driverRef,
                            hub.hubId(),
                            purpose.purposeCode(),
                            evaluatedCategories,
                            DecisionReasonCode.MATERIAL_NOTICE_RECONFIRMATION_REQUIRED,
                            "Material privacy notice update " + notice.noticeVersion()
                                    + " requires driver re-confirmation",
                            grant.grantId(),
                            grant.safeguardId(),
                            correlationId,
                            now);
                }
            }
        }

        if (!requestedCategories.isEmpty()) {
            for (String category : requestedCategories) {
                if (!purpose.dataCategories().contains(category)
                        || !grant.dataCategories().contains(category)) {
                    return deny(
                            tenantId,
                            driverRef,
                            hub.hubId(),
                            purpose.purposeCode(),
                            evaluatedCategories,
                            DecisionReasonCode.DATA_CATEGORY_NOT_CONSENTED,
                            "Requested data category is not covered by active consent grant: " + category,
                            grant.grantId(),
                            grant.safeguardId(),
                            correlationId,
                            now);
                }
            }
        }

        SafeguardService.SafeguardAssessment safeguardAssessment =
                safeguardService.evaluateHubSafeguard(tenantId, hub, now);
        if (!safeguardAssessment.isValid()) {
            DecisionReasonCode reasonCode = "SAFEGUARD_EXPIRED".equals(safeguardAssessment.failureCode())
                    ? DecisionReasonCode.SAFEGUARD_EXPIRED
                    : DecisionReasonCode.NO_VALID_SAFEGUARD;
            UUID safeguardId = safeguardAssessment.safeguard() != null
                    ? safeguardAssessment.safeguard().safeguardId()
                    : null;
            return deny(
                    tenantId,
                    driverRef,
                    hub.hubId(),
                    purpose.purposeCode(),
                    evaluatedCategories,
                    reasonCode,
                    safeguardAssessment.failureDetail(),
                    grant.grantId(),
                    safeguardId,
                    correlationId,
                    now);
        }

        SafeguardRecord safeguard = safeguardAssessment.safeguard();
        int ttlSeconds = computeBoundedTtl(now, grant, safeguard);
        return new DecisionResult(
                UUID.randomUUID(),
                tenantId.value(),
                driverRef,
                hub.hubId(),
                purpose.purposeCode(),
                evaluatedCategories,
                DecisionOutcome.PERMIT,
                DecisionReasonCode.GRANT_AND_SAFEGUARD_VALID,
                "Active roaming consent grant and valid KVKK transfer safeguard verified",
                ttlSeconds,
                false,
                now,
                now.plusSeconds(ttlSeconds),
                grant.grantId(),
                safeguard.safeguardId(),
                POLICY_VERSION,
                correlationId);
    }

    private static DecisionResult deny(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> categories,
            DecisionReasonCode reasonCode,
            String detail,
            UUID grantId,
            UUID safeguardId,
            String correlationId,
            Instant now) {
        return new DecisionResult(
                UUID.randomUUID(),
                tenantId.value(),
                driverRef,
                hubId,
                purposeCode,
                categories,
                DecisionOutcome.DENY,
                reasonCode,
                detail,
                0,
                true,
                now,
                now,
                grantId,
                safeguardId,
                POLICY_VERSION,
                correlationId);
    }

    private static int computeBoundedTtl(Instant now, ConsentGrant grant, SafeguardRecord safeguard) {
        long bounded = MAX_CACHE_TTL_SECONDS;
        if (grant.expiresAt() != null) {
            bounded = Math.min(bounded, Duration.between(now, grant.expiresAt()).getSeconds());
        }
        if (safeguard.expiresAt() != null) {
            bounded = Math.min(bounded, Duration.between(now, safeguard.expiresAt()).getSeconds());
        }
        if (safeguard.mechanism() == SafeguardMechanism.KVKK_STANDARD_CONTRACT
                && safeguard.kvkkNotifiedAt() == null) {
            bounded = Math.min(bounded, Duration.between(now, safeguard.notificationDeadline()).getSeconds());
        }
        return (int) Math.max(1L, bounded);
    }

    private static Set<String> effectiveCategories(Set<String> requested, Set<String> fallback) {
        return requested.isEmpty() ? fallback : requested;
    }

    private static Set<String> normalizeCategories(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new TreeSet<>();
        for (String category : raw) {
            if (category == null || category.isBlank()) {
                throw new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "DATA_CATEGORY_INVALID",
                        "requestedDataCategories must not contain blank entries");
            }
            normalized.add(category.trim());
        }
        return Set.copyOf(normalized);
    }

    public record EvaluateDecisionCommand(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> requestedDataCategories,
            String vehicleRef,
            String correlationId) {
    }
}

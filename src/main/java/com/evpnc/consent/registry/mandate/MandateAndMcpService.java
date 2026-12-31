package com.evpnc.consent.registry.mandate;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.shared.EvjListBounds;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Orchestrates family-local EV agent mandates, per-vehicle/day/month caps, agent kill switches,
 * consent + KVKK safeguard gates, and unified-traceparent CloudEvents outbox emission (CON-40).
 */
@Service
public class MandateAndMcpService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 220;
    private static final String TOPIC_DECISION_LOGGED = "ev.consent.decision-logged.v1";
    private static final List<McpToolDescriptor> CATALOG = List.of(
            new McpToolDescriptor("ev.charging.preauthorize", "ev.charging.preauthorize", true, true, true,
                    "asp:ev-pnc:ev.charging.preauthorize:v1"),
            new McpToolDescriptor("ev.consent.evaluate", "ev.consent.evaluate", false, false, true,
                    "asp:ev-pnc:ev.consent.evaluate:v1"),
            new McpToolDescriptor("ev.rights.submit", "ev.rights.submit", true, true, true,
                    "asp:ev-pnc:ev.rights.submit:v1"));

    private final JdbcMandateRepository repo;
    private final GrantRepository grantRepo;
    private final SafeguardService safeguardService;
    private final CatalogueService catalogueService;
    private final TenantScopeService tenantScopeService;
    private final OutboxRepository outboxRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int defaultPageSize;
    private final int maxListWindow;

    public MandateAndMcpService(JdbcMandateRepository repo, GrantRepository grantRepo,
            SafeguardService safeguardService, CatalogueService catalogueService,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock) {
        this(repo, grantRepo, safeguardService, catalogueService, tenantScopeService,
                outboxRepo, objectMapper, clock, 50, 200);
    }

    @Autowired
    public MandateAndMcpService(JdbcMandateRepository repo, GrantRepository grantRepo,
            SafeguardService safeguardService, CatalogueService catalogueService,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock,
            @Value("${registry.evj.default-page-size:50}") int defaultPageSize,
            @Value("${registry.evj.max-list-window:200}") int maxListWindow) {
        this.repo = repo;
        this.grantRepo = grantRepo;
        this.safeguardService = safeguardService;
        this.catalogueService = catalogueService;
        this.tenantScopeService = tenantScopeService;
        this.outboxRepo = outboxRepo;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.defaultPageSize = Math.max(1, defaultPageSize);
        this.maxListWindow = Math.max(1, maxListWindow);
    }

    public List<McpToolDescriptor> listTools() {
        return CATALOG;
    }

    public CreateMandateResult createMandate(
            TenantId tenantId, PrincipalContext principal, String idempotencyKey, CreateCommand cmd) {
        String cleanKey = requireKey(idempotencyKey);
        if (cmd == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "REQUEST_MISSING", "Mandate payload required");
        }
        tenantScopeService.assertPrincipalCanActForDriver(principal, cmd.driverRef());
        Instant now = clock.instant();
        if (cmd.expiresAt() == null || !cmd.expiresAt().isAfter(now)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "MANDATE_EXPIRES_AT_INVALID",
                    "expiresAt must be a non-null future timestamp");
        }
        AgentMandate candidate = new AgentMandate(UUID.randomUUID(), tenantId, cmd.agentId(), cmd.driverRef(),
                cmd.vehicleId(), MandateStatus.ACTIVE, cmd.scopes(), cmd.perTxCapMinor(), cmd.dailyCapMinor(),
                cmd.monthlyCapMinor(), cmd.currency(), cmd.allowedCounterparties(), cmd.expiresAt(),
                null, null, now, now);
        String scopedKey = "mandate:" + cleanKey;
        String fp = sha256(String.join("|", candidate.agentId(), candidate.driverRef(), candidate.vehicleId(),
                String.join(",", new TreeSet<>(candidate.scopes())), String.valueOf(candidate.perTxCapMinor()),
                String.valueOf(candidate.dailyCapMinor()), String.valueOf(candidate.monthlyCapMinor()),
                candidate.currency(), String.join(",", new TreeSet<>(candidate.allowedCounterparties())),
                candidate.expiresAt().toString()));
        return repo.inMandateLock(tenantId, () -> {
            Optional<MandateIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different mandate payload");
                }
                AgentMandate existing = repo.findMandate(tenantId, idem.get().mandateId())
                        .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND",
                                "Mandate not found"));
                return new CreateMandateResult(existing, false);
            }
            repo.saveMandate(candidate);
            repo.saveIdempotency(tenantId, scopedKey, fp, candidate.mandateId(), null);
            return new CreateMandateResult(candidate, true);
        });
    }

    public MandateView getMandate(TenantId tenantId, PrincipalContext principal, UUID mandateId) {
        AgentMandate mandate = repo.findMandate(tenantId, mandateId)
                .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
        tenantScopeService.assertPrincipalCanActForDriver(principal, mandate.driverRef());
        return toView(tenantId, mandate, clock.instant());
    }

    public List<MandateView> listMandatesByDriver(
            TenantId tenantId, PrincipalContext principal, String driverRef, Integer page, Integer size) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        tenantScopeService.assertPrincipalCanActForDriver(principal, driverRef);
        Pageable pageable = EvjListBounds.toPageRequest(page, size, defaultPageSize, maxListWindow);
        Instant now = clock.instant();
        return repo.findMandatesByDriver(tenantId, driverRef.trim(), pageable).stream()
                .map(m -> toView(tenantId, m, now))
                .toList();
    }

    public MandateView revokeMandate(TenantId tenantId, PrincipalContext principal, UUID mandateId, String reason) {
        return repo.inMandateLock(tenantId, () -> {
            AgentMandate existing = repo.findMandate(tenantId, mandateId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
            tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());
            Instant now = clock.instant();
            if (existing.status() == MandateStatus.REVOKED) {
                return toView(tenantId, existing, now);
            }
            AgentMandate revoked = repo.saveMandate(existing.revoke(reason, now));
            return toView(tenantId, revoked, now);
        });
    }

    public AgentKillSwitchEntity setKillSwitch(TenantId tenantId, String agentId, Boolean enabled, String reason) {
        if (agentId == null || agentId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "AGENT_ID_MISSING", "agentId must not be blank");
        }
        if (enabled == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "KILL_SWITCH_ENABLED_MISSING", "enabled must not be null");
        }
        return repo.inMandateLock(tenantId,
                () -> repo.saveKillSwitch(tenantId, agentId.trim(), enabled, reason, clock.instant()));
    }

    public InvokeResult invokeTool(TenantId tenantId, PrincipalContext principal, String idempotencyKey,
            String toolName, InvokeCommand cmd, String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        McpToolDescriptor tool = CATALOG.stream().filter(t -> t.name().equals(toolName)).findFirst().orElseThrow(
                () -> new DomainException(ErrorKind.NOT_FOUND, "MCP_TOOL_NOT_FOUND", "Unknown MCP tool: " + toolName));
        if (cmd == null || cmd.mandateId() == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "MANDATE_ID_MISSING", "mandateId must not be null");
        }
        String counterparty = cmd.counterpartyId() == null ? "" : cmd.counterpartyId().trim().toLowerCase(Locale.ROOT);
        if (counterparty.isBlank() || counterparty.length() > 128) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "COUNTERPARTY_MISSING",
                    "counterpartyId must be 1..128 chars");
        }
        if (cmd.amountMinor() < 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "AMOUNT_INVALID", "amountMinor must be >= 0");
        }
        String normalizedPurpose = (cmd.purposeCode() == null || cmd.purposeCode().isBlank())
                ? "" : cmd.purposeCode().trim().toUpperCase(Locale.ROOT);
        if (tool.requiresConsent() && normalizedPurpose.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "PURPOSE_CODE_MISSING", "purposeCode required");
        }
        String scopedKey = "invoke:" + toolName + ":" + cleanKey;
        String fp = sha256(String.join("|", cmd.mandateId().toString(), toolName, counterparty,
                normalizedPurpose, Long.toString(cmd.amountMinor()), Boolean.toString(cmd.dryRun())));
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        DenialMeta denialMeta = new DenialMeta();

        try {
            return repo.inMandateLock(tenantId, () -> {
                Instant now = clock.instant();
                AgentMandate mandate = repo.findMandate(tenantId, cmd.mandateId()).orElseThrow(
                        () -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
                tenantScopeService.assertPrincipalCanActForDriver(principal, mandate.driverRef());
                Optional<MandateIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
                if (idem.isPresent()) {
                    if (!idem.get().fingerprint().equals(fp)) {
                        throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                                "Idempotency-Key already bound to a different MCP invocation payload");
                    }
                    return readResult(idem.get().responseJson()).asReplayed();
                }
                denialMeta.capture(mandate, now);

                if (repo.isKillSwitchEnabled(tenantId, mandate.agentId())) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "AGENT_KILL_SWITCH_ACTIVE",
                            "Kill switch is active for agent " + mandate.agentId());
                }
                if (mandate.effectiveStatusAt(now) != MandateStatus.ACTIVE) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_NOT_ACTIVE", "Mandate is not ACTIVE");
                }
                if (!mandate.permitsScope(tool.requiredScope())) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_SCOPE_FORBIDDEN",
                            "Mandate excludes required scope " + tool.requiredScope());
                }
                if (!mandate.permitsCounterparty(counterparty)) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_COUNTERPARTY_FORBIDDEN",
                            "Counterparty not in mandate allow-list: " + counterparty);
                }
                UUID consentId = resolveActiveConsentAndSafeguard(tenantId, mandate.driverRef(), counterparty,
                        normalizedPurpose, tool.requiresConsent(), now);
                denialMeta.consentId = consentId;

                String dayKey = "DAY:" + LocalDate.ofInstant(now, ZoneOffset.UTC);
                String monthKey = "MONTH:" + YearMonth.from(LocalDate.ofInstant(now, ZoneOffset.UTC));
                long dailySpent = repo.getVehiclePeriodSpent(tenantId, mandate.vehicleId(), dayKey);
                long monthlySpent = repo.getVehiclePeriodSpent(tenantId, mandate.vehicleId(), monthKey);
                if (cmd.amountMinor() > mandate.perTxCapMinor()) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_PER_TX_CAP_EXCEEDED",
                            "Requested amount exceeds per-tx cap");
                }
                if (mandate.dailyCapMinor() - dailySpent < cmd.amountMinor()) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_DAILY_CAP_EXCEEDED",
                            "Requested amount exceeds daily cap");
                }
                if (mandate.monthlyCapMinor() - monthlySpent < cmd.amountMinor()) {
                    throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_MONTHLY_CAP_EXCEEDED",
                            "Requested amount exceeds monthly cap");
                }

                long charged = (cmd.dryRun() || !tool.mutating()) ? 0L : cmd.amountMinor();
                if (charged > 0L) {
                    repo.addVehiclePeriodSpent(tenantId, mandate.mandateId(), mandate.vehicleId(), dayKey, charged,
                            now);
                    repo.addVehiclePeriodSpent(tenantId, mandate.mandateId(), mandate.vehicleId(), monthKey, charged,
                            now);
                }
                long remDaily = mandate.dailyCapMinor() - (dailySpent + charged);
                long remMonthly = mandate.monthlyCapMinor() - (monthlySpent + charged);
                McpToolDecisionOutcome outcome = cmd.dryRun()
                        ? McpToolDecisionOutcome.DRY_RUN : McpToolDecisionOutcome.PERMITTED;
                UUID invocationId = UUID.randomUUID();
                repo.saveAudit(tenantId, new McpToolAuditRecord(invocationId, mandate.mandateId(), mandate.agentId(),
                        tool.name(), outcome, outcome.name(), consentId, counterparty, charged, cmd.dryRun(),
                        traceparent, now));
                InvokeResult result = new InvokeResult(invocationId, tool.name(), outcome.name(), cmd.dryRun(), false,
                        mandate.agentId(), mandate.mandateId(), consentId, mandate.vehicleId(), counterparty,
                        charged, remDaily, remMonthly, traceparent);
                repo.saveIdempotency(tenantId, scopedKey, fp, mandate.mandateId(), writeResult(result));
                if (!cmd.dryRun()) {
                    enqueueDecisionEvent(tenantId, mandate, consentId, tool.name(), counterparty, charged,
                            outcome.name(), invocationId, "McpToolInvoked", correlationId, traceparent, now);
                }
                return result;
            });
        } catch (DomainException ex) {
            if (denialMeta.mandate != null && ex.getErrorKind() == ErrorKind.FORBIDDEN) {
                recordDenial(tenantId, denialMeta, tool.name(), ex.getErrorCode(), counterparty, cmd.amountMinor(),
                        cmd.dryRun(), correlationId, traceparent);
            }
            throw ex;
        }
    }

    private void recordDenial(TenantId tenantId, DenialMeta meta, String toolName, String reasonCode,
            String counterparty, long amountMinor, boolean dryRun, String correlationId, String traceparent) {
        repo.inTenantTransaction(tenantId, () -> {
            UUID auditId = UUID.randomUUID();
            repo.saveAudit(tenantId, new McpToolAuditRecord(auditId, meta.mandate.mandateId(),
                    meta.mandate.agentId(), toolName, McpToolDecisionOutcome.DENIED, reasonCode, meta.consentId,
                    counterparty, amountMinor, dryRun, traceparent, meta.now));
            enqueueDecisionEvent(tenantId, meta.mandate, meta.consentId, toolName, counterparty, amountMinor,
                    "DENIED:" + reasonCode, auditId, "McpToolDenied", correlationId, traceparent, meta.now);
        });
    }

    private void enqueueDecisionEvent(TenantId tenantId, AgentMandate mandate, UUID consentId, String toolName,
            String counterparty, long amountMinor, String outcome, UUID eventId, String eventType,
            String correlationId, String traceparent, Instant now) {
        if (outboxRepo == null) {
            return;
        }
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "agent.id", mandate.agentId(),
                "mandate.id", mandate.mandateId().toString(),
                "consent.id", consentId == null ? null : consentId.toString(),
                "toolName", toolName,
                "vehicleId", mandate.vehicleId(),
                "counterpartyId", counterparty,
                "amountMinor", amountMinor,
                "outcome", outcome);
        Map<String, String> headers = new LinkedHashMap<>();
        OutboxSupport.applyDefaultCloudEventHeaders(headers, eventId, TOPIC_DECISION_LOGGED, now,
                mandate.mandateId(), traceparent, correlationId, mandate.mandateId(), tenantId.value(), true);
        outboxRepo.insertIdempotent(OutboxEvent.pending(OutboxSupport.PRODUCER_CONSENT_REGISTRY, tenantId.value(),
                "CONSENT_DECISION", mandate.mandateId(), now.toEpochMilli(), mandate.driverRef(), eventId, eventType,
                TOPIC_DECISION_LOGGED, tenantId.value() + ":" + mandate.mandateId(), writeJson(payload),
                writeJson(headers), correlationId, traceparent, 0, now));
    }

    private UUID resolveActiveConsentAndSafeguard(
            TenantId tenantId, String driverRef, String hubId, String purposeCode, boolean required, Instant now) {
        if (!required) {
            return null;
        }
        RoamingHub hub = catalogueService.findHub(tenantId, hubId).filter(RoamingHub::active).orElseThrow(
                () -> new DomainException(ErrorKind.FORBIDDEN, "HUB_NOT_ACTIVE", "Active hub required for " + hubId));
        SafeguardService.SafeguardAssessment sg = safeguardService.evaluateHubSafeguard(tenantId, hub, now);
        if (!sg.isValid()) {
            throw new DomainException(ErrorKind.FORBIDDEN,
                    sg.failureCode() == null ? "SAFEGUARD_INVALID" : sg.failureCode(), sg.failureDetail());
        }
        Optional<ConsentGrant> active = grantRepo.findByTenantDriverHubPurpose(tenantId, driverRef, hubId, purposeCode)
                .stream().filter(g -> g.effectiveStatusAt(now) == GrantStatus.ACTIVE).findFirst();
        if (active.isEmpty()) {
            throw new DomainException(ErrorKind.FORBIDDEN, "CONSENT_NOT_ACTIVE",
                    "Active driver consent required for " + hubId + " and " + purposeCode);
        }
        return active.get().grantId();
    }

    private MandateView toView(TenantId tenantId, AgentMandate m, Instant now) {
        String dayKey = "DAY:" + LocalDate.ofInstant(now, ZoneOffset.UTC);
        String monthKey = "MONTH:" + YearMonth.from(LocalDate.ofInstant(now, ZoneOffset.UTC));
        long dailySpent = repo.getVehiclePeriodSpent(tenantId, m.vehicleId(), dayKey);
        long monthlySpent = repo.getVehiclePeriodSpent(tenantId, m.vehicleId(), monthKey);
        return new MandateView(m, m.effectiveStatusAt(now), dailySpent, monthlySpent);
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_MISSING", "Idempotency-Key required");
        }
        String trimmed = key.trim();
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_TOO_LONG",
                    "Idempotency-Key must be <= 220 characters");
        }
        return trimmed;
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing MCP JSON", ex);
        }
    }

    private String writeResult(InvokeResult res) {
        return writeJson(res);
    }

    private InvokeResult readResult(String json) {
        try {
            return objectMapper.readValue(json, InvokeResult.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed deserializing MCP invoke result", ex);
        }
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static final class DenialMeta {
        AgentMandate mandate;
        Instant now;
        UUID consentId;

        void capture(AgentMandate m, Instant ts) {
            this.mandate = m;
            this.now = ts;
        }
    }

    public record CreateCommand(String agentId, String driverRef, String vehicleId, Set<String> scopes,
            long perTxCapMinor, long dailyCapMinor, long monthlyCapMinor, String currency,
            Set<String> allowedCounterparties, Instant expiresAt) {
    }

    public record InvokeCommand(
            UUID mandateId, String counterpartyId, String purposeCode, long amountMinor, boolean dryRun) {
    }

    public record CreateMandateResult(AgentMandate mandate, boolean created) {
    }

    public record MandateView(
            AgentMandate mandate, MandateStatus effectiveStatus, long dailySpentMinor, long monthlySpentMinor) {
    }

    public record InvokeResult(UUID invocationId, String toolName, String outcome, boolean dryRun, boolean replayed,
            String agentId, UUID mandateId, UUID consentId, String vehicleId, String counterpartyId,
            long chargedMinor, long remainingDailyMinor, long remainingMonthlyMinor, String traceparent) {
        InvokeResult asReplayed() {
            return new InvokeResult(invocationId, toolName, outcome, dryRun, true, agentId, mandateId, consentId,
                    vehicleId, counterpartyId, chargedMinor, remainingDailyMinor, remainingMonthlyMinor, traceparent);
        }
    }
}

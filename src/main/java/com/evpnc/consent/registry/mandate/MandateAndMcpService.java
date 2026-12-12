package com.evpnc.consent.registry.mandate;

import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Orchestrates family-local EV agent mandates, per-vehicle/day/month caps, agent kill switches,
 * consent-aware MCP tool execution, and CloudEvents outbox emission (CON-40).
 */
@Service
public class MandateAndMcpService {

    private static final List<McpToolDescriptor> CATALOG = List.of(
            new McpToolDescriptor("ev.charging.preauthorize", "ev.charging.preauthorize", true, true, true,
                    "asp:ev-pnc:ev.charging.preauthorize:v1"),
            new McpToolDescriptor("ev.consent.evaluate", "ev.consent.evaluate", false, false, true,
                    "asp:ev-pnc:ev.consent.evaluate:v1"),
            new McpToolDescriptor("ev.rights.submit", "ev.rights.submit", true, true, true,
                    "asp:ev-pnc:ev.rights.submit:v1"));

    private final JdbcMandateRepository repo;
    private final GrantRepository grantRepo;
    private final OutboxRepository outboxRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public MandateAndMcpService(JdbcMandateRepository repo, GrantRepository grantRepo, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock) {
        this.repo = repo;
        this.grantRepo = grantRepo;
        this.outboxRepo = outboxRepo;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public List<McpToolDescriptor> listTools() {
        return CATALOG;
    }

    public CreateMandateResult createMandate(TenantId tenantId, String idempotencyKey, CreateCommand cmd) {
        String cleanKey = requireKey(idempotencyKey);
        String scopedKey = "mandate:" + cleanKey;
        String fp = sha256(String.join("|", cmd.agentId(), cmd.driverRef(), cmd.vehicleId(),
                String.valueOf(cmd.perTxCapMinor()), String.valueOf(cmd.dailyCapMinor()),
                String.valueOf(cmd.monthlyCapMinor()), cmd.currency(), cmd.expiresAt().toString()));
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
            Instant now = clock.instant();
            AgentMandate mandate = new AgentMandate(UUID.randomUUID(), tenantId, cmd.agentId(), cmd.driverRef(),
                    cmd.vehicleId(), MandateStatus.ACTIVE, cmd.scopes(), cmd.perTxCapMinor(), cmd.dailyCapMinor(),
                    cmd.monthlyCapMinor(), cmd.currency(), cmd.allowedCounterparties(), cmd.expiresAt(),
                    null, null, now, now);
            repo.saveMandate(mandate);
            repo.saveIdempotency(tenantId, scopedKey, fp, mandate.mandateId(), null);
            return new CreateMandateResult(mandate, true);
        });
    }

    public MandateView getMandate(TenantId tenantId, UUID mandateId) {
        AgentMandate mandate = repo.findMandate(tenantId, mandateId)
                .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
        Instant now = clock.instant();
        return toView(tenantId, mandate, now);
    }

    public MandateView revokeMandate(TenantId tenantId, UUID mandateId, String reason) {
        return repo.inMandateLock(tenantId, () -> {
            AgentMandate existing = repo.findMandate(tenantId, mandateId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
            Instant now = clock.instant();
            AgentMandate revoked = repo.saveMandate(existing.revoke(reason, now));
            return toView(tenantId, revoked, now);
        });
    }

    public AgentKillSwitchEntity setKillSwitch(TenantId tenantId, String agentId, boolean enabled, String reason) {
        if (agentId == null || agentId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "AGENT_ID_MISSING", "agentId must not be blank");
        }
        return repo.saveKillSwitch(tenantId, agentId.trim(), enabled, reason, clock.instant());
    }

    public InvokeResult invokeTool(TenantId tenantId, String idempotencyKey, String toolName, InvokeCommand cmd,
            String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        McpToolDescriptor tool = CATALOG.stream().filter(t -> t.name().equals(toolName)).findFirst().orElseThrow(
                () -> new DomainException(ErrorKind.NOT_FOUND, "MCP_TOOL_NOT_FOUND", "Unknown MCP tool: " + toolName));
        String counterparty = cmd.counterpartyId() == null ? "" : cmd.counterpartyId().trim().toLowerCase(Locale.ROOT);
        if (counterparty.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "COUNTERPARTY_MISSING", "counterpartyId required");
        }
        if (cmd.amountMinor() < 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "AMOUNT_INVALID", "amountMinor must be >= 0");
        }
        String scopedKey = "invoke:" + toolName + ":" + cleanKey;
        String fp = sha256(String.join("|", cmd.mandateId().toString(), toolName, counterparty,
                String.valueOf(cmd.purposeCode()), Long.toString(cmd.amountMinor()), Boolean.toString(cmd.dryRun())));

        return repo.inMandateLock(tenantId, () -> {
            Optional<MandateIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different MCP invocation payload");
                }
                InvokeResult prior = readResult(idem.get().responseJson());
                return prior.asReplayed();
            }
            Instant now = clock.instant();
            AgentMandate mandate = repo.findMandate(tenantId, cmd.mandateId()).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "MANDATE_NOT_FOUND", "Mandate not found"));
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
            UUID consentId = resolveActiveConsent(tenantId, mandate.driverRef(), counterparty, cmd.purposeCode(),
                    tool.requiresConsent(), now);

            String dayKey = "DAY:" + LocalDate.ofInstant(now, ZoneOffset.UTC);
            String monthKey = "MONTH:" + YearMonth.from(LocalDate.ofInstant(now, ZoneOffset.UTC));
            long dailySpent = repo.getPeriodSpent(tenantId, mandate.mandateId(), dayKey);
            long monthlySpent = repo.getPeriodSpent(tenantId, mandate.mandateId(), monthKey);
            if (cmd.amountMinor() > mandate.perTxCapMinor()) {
                throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_PER_TX_CAP_EXCEEDED",
                        "Requested amount exceeds per-tx cap");
            }
            if (dailySpent + cmd.amountMinor() > mandate.dailyCapMinor()) {
                throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_DAILY_CAP_EXCEEDED",
                        "Requested amount exceeds daily cap");
            }
            if (monthlySpent + cmd.amountMinor() > mandate.monthlyCapMinor()) {
                throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_MONTHLY_CAP_EXCEEDED",
                        "Requested amount exceeds monthly cap");
            }

            long charged = cmd.dryRun() ? 0L : cmd.amountMinor();
            if (!cmd.dryRun() && charged > 0L) {
                repo.addPeriodSpent(tenantId, mandate.mandateId(), mandate.vehicleId(), dayKey, charged, now);
                repo.addPeriodSpent(tenantId, mandate.mandateId(), mandate.vehicleId(), monthKey, charged, now);
            }
            long remDaily = mandate.dailyCapMinor() - (dailySpent + charged);
            long remMonthly = mandate.monthlyCapMinor() - (monthlySpent + charged);
            McpToolDecisionOutcome outcome = cmd.dryRun()
                    ? McpToolDecisionOutcome.DRY_RUN : McpToolDecisionOutcome.PERMITTED;
            UUID invocationId = UUID.randomUUID();
            String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
            repo.saveAudit(tenantId, new McpToolAuditRecord(invocationId, mandate.mandateId(), mandate.agentId(),
                    tool.name(), outcome, outcome.name(), consentId, counterparty, charged, cmd.dryRun(),
                    traceparent, now));
            InvokeResult result = new InvokeResult(invocationId, tool.name(), outcome.name(), cmd.dryRun(), false,
                    mandate.agentId(), mandate.mandateId(), consentId, mandate.vehicleId(), counterparty,
                    charged, remDaily, remMonthly, traceparent);
            repo.saveIdempotency(tenantId, scopedKey, fp, mandate.mandateId(), writeResult(result));
            if (!cmd.dryRun()) {
                Map<String, Object> eventPayload = OutboxSupport.orderedMap(
                        "agent.id", mandate.agentId(),
                        "mandate.id", mandate.mandateId().toString(),
                        "consent.id", consentId == null ? null : consentId.toString(),
                        "toolName", tool.name(),
                        "vehicleId", mandate.vehicleId(),
                        "counterpartyId", counterparty,
                        "amountMinor", charged,
                        "outcome", outcome.name());
                OutboxSupport.enqueueEvent(outboxRepo, objectMapper, tenantId.value(), "CONSENT_DECISION",
                        mandate.mandateId(), now.toEpochMilli(), mandate.driverRef(), invocationId,
                        "McpToolInvoked", "ev.consent.decision-logged.v1",
                        tenantId.value() + ":" + mandate.mandateId(), eventPayload,
                        correlationId, mandate.mandateId(), 0, now);
            }
            return result;
        });
    }

    private UUID resolveActiveConsent(
            TenantId tenantId, String driverRef, String hubId, String purposeCode, boolean required, Instant now) {
        String normalizedPurpose = (purposeCode == null || purposeCode.isBlank())
                ? null : purposeCode.trim().toUpperCase(Locale.ROOT);
        Optional<ConsentGrant> active = grantRepo.findByTenantDriverAndHub(tenantId, driverRef, hubId).stream()
                .filter(g -> g.effectiveStatusAt(now) == GrantStatus.ACTIVE)
                .filter(g -> normalizedPurpose == null || g.purposeCode().equals(normalizedPurpose))
                .findFirst();
        if (required && active.isEmpty()) {
            throw new DomainException(ErrorKind.FORBIDDEN, "CONSENT_NOT_ACTIVE",
                    "Active driver consent required for " + hubId);
        }
        return active.map(ConsentGrant::grantId).orElse(null);
    }

    private MandateView toView(TenantId tenantId, AgentMandate m, Instant now) {
        String dayKey = "DAY:" + LocalDate.ofInstant(now, ZoneOffset.UTC);
        String monthKey = "MONTH:" + YearMonth.from(LocalDate.ofInstant(now, ZoneOffset.UTC));
        long dailySpent = repo.getPeriodSpent(tenantId, m.mandateId(), dayKey);
        long monthlySpent = repo.getPeriodSpent(tenantId, m.mandateId(), monthKey);
        return new MandateView(m, m.effectiveStatusAt(now), dailySpent, monthlySpent);
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_MISSING", "Idempotency-Key required");
        }
        return key.trim();
    }

    private String writeResult(InvokeResult res) {
        try {
            return objectMapper.writeValueAsString(res);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed serializing MCP invoke result", ex);
        }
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

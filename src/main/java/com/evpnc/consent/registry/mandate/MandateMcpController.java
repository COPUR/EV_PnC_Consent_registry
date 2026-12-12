package com.evpnc.consent.registry.mandate;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST + guarded MCP tool endpoints for EV family agent mandates (CON-40 / EV-J-MCP).
 */
@RestController
public class MandateMcpController {

    private final MandateAndMcpService service;
    private final TenantRequestResolver tenantRequestResolver;

    public MandateMcpController(MandateAndMcpService service, TenantRequestResolver tenantRequestResolver) {
        this.service = service;
        this.tenantRequestResolver = tenantRequestResolver;
    }

    @PostMapping({"/v1/mandates", "/api/v1/mandates"})
    public ResponseEntity<MandateResponse> createMandate(
            @RequestHeader HttpHeaders headers, @RequestBody CreateMandateRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        MandateAndMcpService.CreateMandateResult res = service.createMandate(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"),
                new MandateAndMcpService.CreateCommand(req.agentId(), req.driverRef(), req.vehicleId(), req.scopes(),
                        req.perTxCapMinor(), req.dailyCapMinor(), req.monthlyCapMinor(), req.currency(),
                        req.allowedCounterparties(), req.expiresAt()));
        MandateAndMcpService.MandateView view = service.getMandate(
                scope.tenantId(), scope.principal(), res.mandate().mandateId());
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(MandateResponse.from(view));
    }

    @GetMapping({"/v1/mandates/{mandateId}", "/api/v1/mandates/{mandateId}"})
    public MandateResponse getMandate(@RequestHeader HttpHeaders headers, @PathVariable UUID mandateId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return MandateResponse.from(service.getMandate(scope.tenantId(), scope.principal(), mandateId));
    }

    @PostMapping({"/v1/mandates/{mandateId}/revoke", "/api/v1/mandates/{mandateId}/revoke"})
    public MandateResponse revokeMandate(@RequestHeader HttpHeaders headers, @PathVariable UUID mandateId,
            @RequestBody(required = false) RevokeMandateRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return MandateResponse.from(service.revokeMandate(
                scope.tenantId(), scope.principal(), mandateId, req == null ? null : req.reason()));
    }

    @PostMapping({"/v1/agents/{agentId}/kill-switch", "/api/v1/agents/{agentId}/kill-switch"})
    public KillSwitchResponse toggleKillSwitch(@RequestHeader HttpHeaders headers, @PathVariable String agentId,
            @RequestBody KillSwitchRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        PrincipalRole role = scope.principal().role();
        if (role != PrincipalRole.ADMIN && role != PrincipalRole.DPO) {
            throw new DomainException(ErrorKind.FORBIDDEN, "KILL_SWITCH_ROLE_FORBIDDEN",
                    "Only ADMIN or DPO may toggle agent kill switches");
        }
        AgentKillSwitchEntity saved = service.setKillSwitch(
                scope.tenantId(), agentId, req.enabled(), req.reason());
        return new KillSwitchResponse(
                saved.agentId(), saved.enabled(), saved.reason(), saved.updatedAt().toInstant());
    }

    @GetMapping({"/v1/mcp/tools", "/api/v1/mcp/tools"})
    public List<McpToolDescriptor> listTools(@RequestHeader HttpHeaders headers) {
        tenantRequestResolver.resolve(headers);
        return service.listTools();
    }

    @PostMapping({"/v1/mcp/tools/{toolName}/invoke", "/api/v1/mcp/tools/{toolName}/invoke"})
    public ResponseEntity<MandateAndMcpService.InvokeResult> invokeTool(
            @RequestHeader HttpHeaders headers, @PathVariable String toolName, @RequestBody InvokeToolRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        MandateAndMcpService.InvokeResult res = service.invokeTool(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"), toolName,
                new MandateAndMcpService.InvokeCommand(
                        req.mandateId(), req.counterpartyId(), req.purposeCode(),
                        req.amountMinor() == null ? 0L : req.amountMinor(), Boolean.TRUE.equals(req.dryRun())),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(res);
    }

    public record CreateMandateRequest(String agentId, String driverRef, String vehicleId, Set<String> scopes,
            long perTxCapMinor, long dailyCapMinor, long monthlyCapMinor, String currency,
            Set<String> allowedCounterparties, Instant expiresAt) {
    }

    public record RevokeMandateRequest(String reason) {
    }

    public record KillSwitchRequest(Boolean enabled, String reason) {
    }

    public record KillSwitchResponse(String agentId, boolean enabled, String reason, Instant updatedAt) {
    }

    public record InvokeToolRequest(
            UUID mandateId, String counterpartyId, String purposeCode, Long amountMinor, Boolean dryRun) {
    }

    public record MandateResponse(UUID mandateId, String tenantId, String agentId, String driverRef, String vehicleId,
            MandateStatus status, Set<String> scopes, long perTxCapMinor, long dailyCapMinor, long monthlyCapMinor,
            long dailySpentMinor, long monthlySpentMinor, String currency, Set<String> allowedCounterparties,
            Instant expiresAt) {
        static MandateResponse from(MandateAndMcpService.MandateView v) {
            AgentMandate m = v.mandate();
            return new MandateResponse(m.mandateId(), m.tenantId().value(), m.agentId(), m.driverRef(),
                    m.vehicleId(), v.effectiveStatus(), m.scopes(), m.perTxCapMinor(), m.dailyCapMinor(),
                    m.monthlyCapMinor(), v.dailySpentMinor(), v.monthlySpentMinor(), m.currency(),
                    m.allowedCounterparties(), m.expiresAt());
        }
    }
}

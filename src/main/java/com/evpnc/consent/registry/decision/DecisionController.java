package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Policy Decision Point (PDP) REST endpoints enforcing fail-closed roaming consent checks
 * (RC-GATE-001, RC-GATE-003).
 */
@RestController
@RequestMapping("/api/v1/decisions")
public class DecisionController {

    private final DecisionService decisionService;
    private final TenantRequestResolver tenantRequestResolver;

    public DecisionController(
            DecisionService decisionService,
            TenantRequestResolver tenantRequestResolver) {
        this.decisionService = Objects.requireNonNull(decisionService, "decisionService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @PostMapping("/evaluate")
    public ResponseEntity<DecisionResult> evaluate(
            @RequestHeader HttpHeaders headers,
            @RequestBody DecisionEvaluateRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DecisionResult decision = decisionService.evaluate(new DecisionService.EvaluateDecisionCommand(
                scope.tenantId(),
                scope.principal(),
                request.driverRef(),
                request.hubId(),
                request.purposeCode(),
                request.requestedDataCategories(),
                request.vehicleRef(),
                scope.correlationId()));
        CacheControl cacheControl = decision.outcome() == DecisionOutcome.PERMIT
                ? CacheControl.maxAge(decision.ttlSeconds(), TimeUnit.SECONDS).cachePrivate()
                : CacheControl.noStore();
        return ResponseEntity.ok()
                .cacheControl(cacheControl)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(decision);
    }

    @GetMapping("/audit")
    public List<DecisionAuditRecord> listAuditRecords(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return decisionService.listAuditRecords(scope.tenantId());
    }

    public record DecisionEvaluateRequest(
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> requestedDataCategories,
            String vehicleRef) {
    }
}

package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant-isolated REST endpoints for retrieving signed consent receipts (RC-REC-001).
 */
@RestController
@RequestMapping({"/api/v1/grants", "/v1/grants"})
public class ReceiptController {

    private final ReceiptService receiptService;
    private final TenantRequestResolver tenantRequestResolver;
    private final TenantScopeService tenantScopeService;
    private final int maxHistoryWindow;

    public ReceiptController(
            ReceiptService receiptService,
            TenantRequestResolver tenantRequestResolver,
            TenantScopeService tenantScopeService) {
        this(receiptService, tenantRequestResolver, tenantScopeService, 100);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReceiptController(
            ReceiptService receiptService,
            TenantRequestResolver tenantRequestResolver,
            TenantScopeService tenantScopeService,
            @Value("${registry.grants.max-history-window:100}") int maxHistoryWindow) {
        this.receiptService = Objects.requireNonNull(receiptService, "receiptService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.maxHistoryWindow = Math.max(1, maxHistoryWindow);
    }

    @GetMapping("/{grantId}/receipt")
    public ResponseEntity<ConsentReceipt> getLatestReceipt(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        ConsentReceipt receipt = receiptService.requireLatestForGrant(scope.tenantId(), grantId);
        tenantScopeService.assertPrincipalCanActForDriver(
                scope.principal(),
                receipt.piiPrincipal().driverRef());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .eTag("\"v" + receipt.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(receipt);
    }

    @GetMapping("/{grantId}/receipts")
    public ResponseEntity<List<ConsentReceipt>> listReceipts(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId,
            @RequestParam(required = false) Integer limit) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        int boundedLimit = limit == null
                ? maxHistoryWindow
                : Math.min(Math.max(1, limit), maxHistoryWindow);
        List<ConsentReceipt> receipts = receiptService.listForGrantBounded(
                scope.tenantId(), grantId, boundedLimit).receipts();
        tenantScopeService.assertPrincipalCanActForDriver(
                scope.principal(),
                receipts.get(0).piiPrincipal().driverRef());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(receipts);
    }
}

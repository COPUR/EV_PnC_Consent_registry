package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Issues and retrieves tenant-scoped signed consent receipts (RC-REC-001).
 */
@Service
public class ReceiptService {

    private final ReceiptRepository receiptRepository;
    private final ReceiptSigningService signingService;
    private final Clock clock;

    public ReceiptService(
            ReceiptRepository receiptRepository,
            ReceiptSigningService signingService,
            Clock clock) {
        this.receiptRepository = Objects.requireNonNull(
                receiptRepository,
                "receiptRepository must not be null");
        this.signingService = Objects.requireNonNull(signingService, "signingService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public ConsentReceipt issueReceipt(ReceiptIssueCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Instant now = clock.instant();
        UUID receiptId = UUID.randomUUID();
        String jurisdiction = "TR".equals(command.destinationCountry())
                ? "TR-KVKK"
                : "TR-KVKK+CROSS_BORDER";
        List<String> locations = "TR".equals(command.destinationCountry())
                ? List.of("TR")
                : List.of("TR", command.destinationCountry());

        ConsentReceipt.PiiPrincipal principal = new ConsentReceipt.PiiPrincipal(
                command.driverRef(),
                command.sourceChannel(),
                resolveAuthContext(command.sourceChannel()));

        List<ConsentReceipt.PiiController> controllers = List.of(
                new ConsentReceipt.PiiController(
                        command.tenantId().value(),
                        "Tenant eMSP " + command.tenantId().value(),
                        "DATA_CONTROLLER",
                        "TR",
                        "https://privacy.evpnc.example/" + command.tenantId().value() + "/dpo"),
                new ConsentReceipt.PiiController(
                        command.hubId(),
                        command.hubDisplayName(),
                        "TR".equals(command.destinationCountry())
                                ? "DATA_PROCESSOR"
                                : "CROSS_BORDER_RECIPIENT",
                        command.destinationCountry(),
                        "https://privacy.evpnc.example/hubs/" + command.hubId()));

        String withdrawalUri = "https://consent.evpnc.example/api/v1/grants/"
                + command.grantId() + "/revoke";

        ConsentReceipt.PurposeSpecification purposeSpec = new ConsentReceipt.PurposeSpecification(
                command.purposeCode(),
                command.purposeTitle(),
                command.purposeDescription(),
                command.lawfulBasis(),
                "EXPLICIT",
                command.noticeVersion(),
                command.noticeContentHash(),
                command.dataCategories(),
                locations,
                withdrawalUri);

        List<ConsentReceipt.ServiceEntry> services = List.of(new ConsentReceipt.ServiceEntry(
                "roaming-consent-registry",
                "EV PnC Roaming Consent",
                List.of(purposeSpec)));

        ConsentReceipt.SafeguardReference safeguard = new ConsentReceipt.SafeguardReference(
                command.safeguardId(),
                command.hubId(),
                command.safeguardMechanism(),
                command.destinationCountry(),
                command.contractReference(),
                command.kvkkNotifiedAt());

        ConsentReceipt.UnsignedReceipt unsigned = new ConsentReceipt.UnsignedReceipt(
                ConsentReceipt.SCHEMA_VERSION,
                receiptId,
                command.grantId(),
                command.tenantId().value(),
                command.version(),
                command.status(),
                command.language(),
                jurisdiction,
                command.collectionMethod(),
                command.consentTimestamp(),
                now,
                command.expiresAt(),
                command.revokedAt(),
                principal,
                controllers,
                services,
                safeguard,
                false,
                "https://notices.evpnc.example/" + command.purposeCode() + "/" + command.noticeVersion());

        ConsentReceipt signed = signingService.sign(unsigned, now);
        return receiptRepository.save(signed);
    }

    public ConsentReceipt requireLatestForGrant(TenantId tenantId, UUID grantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(grantId, "grantId must not be null");
        return receiptRepository.findLatestByTenantAndGrant(tenantId, grantId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "RECEIPT_NOT_FOUND",
                        "No consent receipt found for grant " + grantId + " in tenant scope"));
    }

    public List<ConsentReceipt> listForGrant(TenantId tenantId, UUID grantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(grantId, "grantId must not be null");
        List<ConsentReceipt> receipts = receiptRepository.findAllByTenantAndGrant(tenantId, grantId);
        if (receipts.isEmpty()) {
            throw new DomainException(
                    ErrorKind.NOT_FOUND,
                    "RECEIPT_NOT_FOUND",
                    "No consent receipt found for grant " + grantId + " in tenant scope");
        }
        return receipts;
    }

    public ReceiptRepository.PagedReceipts listForGrantBounded(
            TenantId tenantId,
            UUID grantId,
            int maxResults) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(grantId, "grantId must not be null");
        ReceiptRepository.PagedReceipts page = receiptRepository.findByTenantAndGrantBounded(
                tenantId, grantId, Math.max(1, maxResults));
        if (page.receipts().isEmpty()) {
            throw new DomainException(
                    ErrorKind.NOT_FOUND,
                    "RECEIPT_NOT_FOUND",
                    "No consent receipt found for grant " + grantId + " in tenant scope");
        }
        return page;
    }

    public List<ConsentReceipt> findByTenantAndIds(TenantId tenantId, Collection<UUID> receiptIds) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (receiptIds == null || receiptIds.isEmpty()) {
            return List.of();
        }
        return receiptRepository.findByTenantAndIds(tenantId, receiptIds);
    }

    private static String resolveAuthContext(String sourceChannel) {
        if (sourceChannel == null) {
            return "OIDC_LOA3";
        }
        switch (sourceChannel) {
            case "EDEVLET_BRIDGE":
                return "EDEVLET_FAPI2";
            case "DPO_CONSOLE":
                return "DPO_SSO_MFA";
            case "MOBILE_APP":
                return "APP_MFA";
            default:
                return "OIDC_LOA3";
        }
    }
}

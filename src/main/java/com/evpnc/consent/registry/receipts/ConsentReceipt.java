package com.evpnc.consent.registry.receipts;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Structured ISO/IEC TS 27560 consent receipt with detached JWS signature metadata (RC-REC-001).
 */
public record ConsentReceipt(
        String schemaVersion,
        UUID receiptId,
        UUID grantId,
        String tenantId,
        int version,
        ReceiptStatus status,
        String language,
        String jurisdiction,
        String collectionMethod,
        Instant consentTimestamp,
        Instant issuedAt,
        Instant expiresAt,
        Instant revokedAt,
        PiiPrincipal piiPrincipal,
        List<PiiController> piiControllers,
        List<ServiceEntry> services,
        SafeguardReference safeguard,
        boolean sensitivePiiCategoriesIncluded,
        String privacyNoticeUri,
        JwsMetadata jws) {

    public static final String SCHEMA_VERSION = "ISO/IEC TS 27560:2023";

    public UnsignedReceipt unsignedPayload() {
        return new UnsignedReceipt(
                schemaVersion,
                receiptId,
                grantId,
                tenantId,
                version,
                status,
                language,
                jurisdiction,
                collectionMethod,
                consentTimestamp,
                issuedAt,
                expiresAt,
                revokedAt,
                piiPrincipal,
                piiControllers,
                services,
                safeguard,
                sensitivePiiCategoriesIncluded,
                privacyNoticeUri);
    }

    public record UnsignedReceipt(
            String schemaVersion,
            UUID receiptId,
            UUID grantId,
            String tenantId,
            int version,
            ReceiptStatus status,
            String language,
            String jurisdiction,
            String collectionMethod,
            Instant consentTimestamp,
            Instant issuedAt,
            Instant expiresAt,
            Instant revokedAt,
            PiiPrincipal piiPrincipal,
            List<PiiController> piiControllers,
            List<ServiceEntry> services,
            SafeguardReference safeguard,
            boolean sensitivePiiCategoriesIncluded,
            String privacyNoticeUri) {
    }

    public record PiiPrincipal(
            String driverRef,
            String channel,
            String authenticationContext) {
    }

    public record PiiController(
            String controllerId,
            String controllerName,
            String role,
            String countryCode,
            String contactUri) {
    }

    public record ServiceEntry(
            String serviceId,
            String serviceName,
            List<PurposeSpecification> purposes) {
    }

    public record PurposeSpecification(
            String purposeCode,
            String purposeTitle,
            String purposeDescription,
            String lawfulBasis,
            String consentType,
            String noticeVersion,
            String noticeContentHash,
            Set<String> dataCategories,
            List<String> processingLocations,
            String withdrawalUri) {

        public PurposeSpecification {
            dataCategories = dataCategories == null
                    ? Set.of()
                    : Collections.unmodifiableSortedSet(new TreeSet<>(dataCategories));
            processingLocations = processingLocations == null
                    ? List.of()
                    : List.copyOf(processingLocations);
        }
    }

    public record SafeguardReference(
            UUID safeguardId,
            String hubId,
            String mechanism,
            String destinationCountry,
            String contractReference,
            Instant kvkkNotifiedAt) {
    }

    public record JwsMetadata(
            String alg,
            String kid,
            String typ,
            String canonicalization,
            String payloadDigestSha256,
            String protectedHeader,
            String signature,
            String jwksUri,
            Instant signedAt) {
    }
}

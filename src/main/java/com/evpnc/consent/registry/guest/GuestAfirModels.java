package com.evpnc.consent.registry.guest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Typed OpenAPI 3.1 payloads for CON-36 / EV-J3 guest ad-hoc charging (AFIR). */
public final class GuestAfirModels {

    private GuestAfirModels() {
    }

    public record PublishAdHocChannelRequest(
            BigDecimal unitPricePerKwh,
            String currency,
            BigDecimal sessionFee,
            Boolean vatIncluded) {
    }

    public record AdHocChannelResponse(
            String evseUid,
            String tenantId,
            BigDecimal unitPricePerKwh,
            String currency,
            BigDecimal sessionFee,
            boolean vatIncluded,
            String legalBasis,
            boolean accountRequired,
            boolean consentRequired,
            Instant updatedAt) {
    }

    public record CreateGuestQuoteRequest(
            String evseUid,
            BigDecimal requestedMaxAmount) {
    }

    public record GuestQuoteResponse(
            UUID quoteId,
            String tenantId,
            String evseUid,
            BigDecimal unitPricePerKwh,
            BigDecimal sessionFee,
            BigDecimal maxAmount,
            String currency,
            boolean vatIncluded,
            String legalBasis,
            boolean consentBundlingProhibited,
            Instant expiresAt) {
    }

    public record GuestPreauthRequest(
            UUID quoteId,
            String paymentMethod,
            BigDecimal amount,
            Boolean marketingConsentRequested,
            Boolean accountSignupForced,
            Boolean simulateDecline) {
    }

    public record GuestPreauthResponse(
            UUID preauthId,
            UUID quoteId,
            String tenantId,
            String evseUid,
            String paymentId,
            String paymentMethod,
            BigDecimal authorizedAmount,
            BigDecimal capturedAmount,
            String currency,
            String status,
            String legalBasis,
            boolean accountRequired,
            Instant updatedAt) {
    }

    public record GuestCaptureRequest(BigDecimal deliveredKwh) {
    }

    public record IdempotentGuestRecord<T>(String fingerprint, T response) {
    }
}

package com.evpnc.consent.registry.guest;

import com.evpnc.consent.registry.guest.GuestAfirModels.AdHocChannelResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.CreateGuestQuoteRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestCaptureRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestQuoteResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.IdempotentGuestRecord;
import com.evpnc.consent.registry.guest.GuestAfirModels.PublishAdHocChannelRequest;
import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Application service for CON-36 / EV-J3 AFIR ad-hoc guest charging without signup or coerced consent. */
@Service
public class GuestAfirService {

    public static final String TOPIC_GUEST_ADHOC = "ev.consent.guest-adhoc-changed.v1";
    private static final String LEGAL_BASIS = "AFIR_AD_HOC_STATUTORY";
    private static final Set<String> ALLOWED_CURRENCIES = Set.of("TRY", "EUR", "AED");
    private static final Set<String> ALLOWED_PAYMENT_METHODS = Set.of("CARD_PRESENT", "QR_WEB_PAY");
    private static final Pattern W3C_TRACEPARENT = Pattern.compile(
            "^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

    private final GuestAfirRepositoryPort repository;
    private final TenantScopeService tenantScopeService;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public GuestAfirService(
            GuestAfirRepositoryPort repository,
            TenantScopeService tenantScopeService,
            OutboxRepository outboxRepository,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.tenantScopeService = Objects.requireNonNull(tenantScopeService, "tenantScopeService must not be null");
        this.outboxRepository = Objects.requireNonNull(outboxRepository, "outboxRepository must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public AdHocChannelResponse publishChannel(
            TenantId tenantId, PrincipalContext principal, String evseUid, PublishAdHocChannelRequest req) {
        requireOperator(tenantId, principal, "Only operator or service roles may publish ad-hoc tariffs");
        String uid = requireText(evseUid, "EVSE_UID_MISSING", "evseUid must not be blank");
        if (req == null || req.unitPricePerKwh() == null || req.sessionFee() == null || req.vatIncluded() == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "CHANNEL_PAYLOAD_INVALID",
                    "unitPricePerKwh, currency, sessionFee, and vatIncluded are required");
        }
        BigDecimal unitPrice = req.unitPricePerKwh().setScale(4, RoundingMode.HALF_UP);
        BigDecimal sessionFee = req.sessionFee().setScale(2, RoundingMode.HALF_UP);
        if (unitPrice.compareTo(BigDecimal.ZERO) <= 0 || sessionFee.compareTo(BigDecimal.ZERO) < 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "TARIFF_PRICE_INVALID",
                    "unitPricePerKwh must be > 0 and sessionFee must be >= 0");
        }
        String currency = requireCurrency(req.currency());
        Instant now = clock.instant();
        AdHocChannelResponse channel = new AdHocChannelResponse(
                uid, tenantId.value(), unitPrice, currency, sessionFee, req.vatIncluded(),
                LEGAL_BASIS, false, false, now);
        return repository.inGuestLock(tenantId, () -> {
            repository.saveChannel(tenantId, channel);
            return channel;
        });
    }

    public AdHocChannelResponse getChannel(TenantId tenantId, PrincipalContext principal, String evseUid) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String uid = requireText(evseUid, "EVSE_UID_MISSING", "evseUid must not be blank");
        return repository.findChannel(tenantId, uid)
                .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "GUEST_CHANNEL_NOT_FOUND",
                        "No ad-hoc tariff channel found for EVSE: " + uid));
    }

    public GuestQuoteResponse createQuote(
            TenantId tenantId, PrincipalContext principal, CreateGuestQuoteRequest req,
            String idempotencyKey, String traceparent) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        validateTraceparentIfPresent(traceparent);
        String key = requireIdempotencyKey(idempotencyKey);
        if (req == null || req.requestedMaxAmount() == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "QUOTE_PAYLOAD_INVALID",
                    "evseUid and requestedMaxAmount are required");
        }
        String uid = requireText(req.evseUid(), "EVSE_UID_MISSING", "evseUid must not be blank");
        BigDecimal maxAmount = req.requestedMaxAmount().setScale(2, RoundingMode.HALF_UP);
        if (maxAmount.compareTo(BigDecimal.ONE) < 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "QUOTE_AMOUNT_INVALID",
                    "requestedMaxAmount must be >= 1.00");
        }
        String scopeKey = "quote:" + uid;
        String fingerprint = uid + "|" + maxAmount.toPlainString();
        return repository.inGuestLock(tenantId, () -> {
            Optional<GuestQuoteResponse> replay = findReplay(
                    tenantId, scopeKey, key, fingerprint, GuestQuoteResponse.class);
            if (replay.isPresent()) {
                return replay.get();
            }
            AdHocChannelResponse channel = repository.findChannel(tenantId, uid)
                    .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "GUEST_CHANNEL_NOT_FOUND",
                            "No ad-hoc tariff channel found for EVSE: " + uid));
            Instant expiresAt = clock.instant().plus(15, ChronoUnit.MINUTES);
            GuestQuoteResponse quote = new GuestQuoteResponse(
                    UUID.randomUUID(), tenantId.value(), uid, channel.unitPricePerKwh(), channel.sessionFee(),
                    maxAmount, channel.currency(), channel.vatIncluded(), LEGAL_BASIS, true, expiresAt);
            repository.saveQuote(tenantId, quote);
            repository.saveIdempotency(tenantId, scopeKey, key, fingerprint, quote);
            return quote;
        });
    }

    public GuestPreauthResponse preauthorize(
            TenantId tenantId, PrincipalContext principal, GuestPreauthRequest req,
            String idempotencyKey, String correlationId, String traceparent) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        validateTraceparentIfPresent(traceparent);
        String key = requireIdempotencyKey(idempotencyKey);
        if (req == null || req.quoteId() == null || req.amount() == null || req.paymentMethod() == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "PREAUTH_PAYLOAD_INVALID",
                    "quoteId, paymentMethod, and amount are required");
        }
        if (Boolean.TRUE.equals(req.marketingConsentRequested()) || Boolean.TRUE.equals(req.accountSignupForced())) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "CONSENT_BUNDLING_FORBIDDEN",
                    "AFIR statutory guest charging must not coerce consent or account signup");
        }
        String method = req.paymentMethod().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_PAYMENT_METHODS.contains(method)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "PAYMENT_METHOD_UNSUPPORTED",
                    "paymentMethod must be CARD_PRESENT or QR_WEB_PAY");
        }
        BigDecimal amount = req.amount().setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(BigDecimal.ONE) < 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "PREAUTH_AMOUNT_INVALID", "amount must be >= 1.00");
        }
        String scopeKey = "preauth:" + req.quoteId();
        String fingerprint = req.quoteId() + "|" + method + "|" + amount.toPlainString()
                + "|" + Boolean.TRUE.equals(req.simulateDecline());
        return repository.inGuestLock(tenantId, () -> {
            Optional<GuestPreauthResponse> replay = findReplay(
                    tenantId, scopeKey, key, fingerprint, GuestPreauthResponse.class);
            if (replay.isPresent()) {
                return replay.get();
            }
            GuestQuoteResponse quote = repository.findQuote(tenantId, req.quoteId())
                    .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "GUEST_QUOTE_NOT_FOUND",
                            "No quote found for quoteId: " + req.quoteId()));
            if (clock.instant().isAfter(quote.expiresAt())) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "GUEST_QUOTE_EXPIRED", "Ad-hoc quote expired");
            }
            if (amount.compareTo(quote.maxAmount()) > 0) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "PREAUTH_EXCEEDS_QUOTE",
                        "Preauth amount exceeds quoted maximum");
            }
            if (Boolean.TRUE.equals(req.simulateDecline())) {
                throw new DomainException(ErrorKind.PAYMENT_REQUIRED, "PAYMENT_DECLINED",
                        "Guest card pre-authorisation declined; no charging session started");
            }
            Instant now = clock.instant();
            UUID preauthId = UUID.randomUUID();
            String paymentId = "pay-guest-" + preauthId.toString().substring(0, 8);
            GuestPreauthResponse saved = new GuestPreauthResponse(
                    preauthId, quote.quoteId(), tenantId.value(), quote.evseUid(), paymentId, method,
                    amount, BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP), quote.currency(),
                    "AUTHORIZED", LEGAL_BASIS, false, now);
            repository.savePreauth(tenantId, saved);
            repository.saveIdempotency(tenantId, scopeKey, key, fingerprint, saved);
            enqueueEvent(tenantId, saved, "GuestPreauthAuthorized", correlationId, traceparent, now);
            return saved;
        });
    }

    public GuestPreauthResponse capture(
            TenantId tenantId, PrincipalContext principal, UUID preauthId, GuestCaptureRequest req,
            String idempotencyKey, String correlationId, String traceparent) {
        requireOperator(tenantId, principal, "Only operator or service roles may capture guest CDRs");
        validateTraceparentIfPresent(traceparent);
        String key = requireIdempotencyKey(idempotencyKey);
        if (preauthId == null || req == null || req.deliveredKwh() == null
                || req.deliveredKwh().compareTo(BigDecimal.ZERO) <= 0) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "CAPTURE_PAYLOAD_INVALID",
                    "deliveredKwh must be > 0");
        }
        BigDecimal kwh = req.deliveredKwh().setScale(3, RoundingMode.HALF_UP);
        String scopeKey = "capture:" + preauthId;
        String fingerprint = preauthId + "|" + kwh.toPlainString();
        return repository.inGuestLock(tenantId, () -> {
            Optional<GuestPreauthResponse> replay = findReplay(
                    tenantId, scopeKey, key, fingerprint, GuestPreauthResponse.class);
            if (replay.isPresent()) {
                return replay.get();
            }
            GuestPreauthResponse existing = repository.findPreauth(tenantId, preauthId)
                    .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "GUEST_PREAUTH_NOT_FOUND",
                            "No preauth found for preauthId: " + preauthId));
            if (!"AUTHORIZED".equals(existing.status())) {
                throw new DomainException(ErrorKind.CONFLICT, "PREAUTH_NOT_CAPTURABLE",
                        "Guest preauth is already in status: " + existing.status());
            }
            GuestQuoteResponse quote = repository.findQuote(tenantId, existing.quoteId())
                    .orElseThrow(() -> new DomainException(ErrorKind.NOT_FOUND, "GUEST_QUOTE_NOT_FOUND",
                            "Quoted tariff missing for preauthId: " + preauthId));
            BigDecimal capturedAmount = kwh.multiply(quote.unitPricePerKwh())
                    .add(quote.sessionFee())
                    .setScale(2, RoundingMode.HALF_UP);
            if (capturedAmount.compareTo(existing.authorizedAmount()) > 0) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "CAPTURE_EXCEEDS_PREAUTH",
                        "Calculated capture exceeds authorized amount");
            }
            Instant now = clock.instant();
            GuestPreauthResponse updated = new GuestPreauthResponse(
                    existing.preauthId(), existing.quoteId(), existing.tenantId(), existing.evseUid(),
                    existing.paymentId(), existing.paymentMethod(), existing.authorizedAmount(), capturedAmount,
                    existing.currency(), "CAPTURED", LEGAL_BASIS, false, now);
            repository.savePreauth(tenantId, updated);
            repository.saveIdempotency(tenantId, scopeKey, key, fingerprint, updated);
            enqueueEvent(tenantId, updated, "GuestChargeCaptured", correlationId, traceparent, now);
            return updated;
        });
    }

    private <T> Optional<T> findReplay(
            TenantId tenantId, String scopeKey, String key, String fingerprint, Class<T> type) {
        Optional<IdempotentGuestRecord<T>> prior = repository.findIdempotency(tenantId, scopeKey, key, type);
        if (prior.isEmpty()) {
            return Optional.empty();
        }
        if (!prior.get().fingerprint().equals(fingerprint)) {
            throw new DomainException(ErrorKind.CONFLICT, "GUEST_IDEMPOTENCY_CONFLICT",
                    "Idempotency-Key reused with different guest AFIR payload");
        }
        return Optional.of(prior.get().response());
    }

    private void enqueueEvent(
            TenantId tenantId, GuestPreauthResponse state, String eventType,
            String correlationId, String rawTraceparent, Instant now) {
        String effectiveTrace = OutboxSupport.resolveOrGenerateTraceparent(rawTraceparent);
        UUID eventId = UUID.randomUUID();
        Map<String, Object> payload = Map.ofEntries(
                Map.entry("preauthId", state.preauthId().toString()),
                Map.entry("quoteId", state.quoteId().toString()),
                Map.entry("evseUid", state.evseUid()),
                Map.entry("paymentId", state.paymentId()),
                Map.entry("status", state.status()),
                Map.entry("authorizedAmount", state.authorizedAmount()),
                Map.entry("capturedAmount", state.capturedAmount()),
                Map.entry("currency", state.currency()),
                Map.entry("legalBasis", LEGAL_BASIS),
                Map.entry("accountRequired", false),
                Map.entry("eventType", eventType));
        Map<String, String> headers = new LinkedHashMap<>();
        OutboxSupport.applyDefaultCloudEventHeaders(headers, eventId, TOPIC_GUEST_ADHOC, now,
                state.preauthId(), effectiveTrace, correlationId, null, tenantId.value(), true);
        outboxRepository.insertIdempotent(OutboxEvent.pending(
                OutboxSupport.PRODUCER_CONSENT_REGISTRY,
                tenantId.value(),
                OutboxSupport.AGGREGATE_RIGHTS_REQUEST,
                state.preauthId(),
                now.toEpochMilli(),
                "guest-adhoc",
                eventId,
                eventType,
                TOPIC_GUEST_ADHOC,
                tenantId.value() + ":" + state.preauthId() + ":" + eventType,
                writeJson(payload),
                writeJson(headers),
                correlationId,
                effectiveTrace,
                0,
                now));
    }

    private void requireOperator(TenantId tenantId, PrincipalContext principal, String msg) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(ErrorKind.FORBIDDEN, "ROLE_NOT_AUTHORIZED", msg);
        }
    }

    private static void validateTraceparentIfPresent(String traceparent) {
        if (traceparent != null && !W3C_TRACEPARENT.matcher(traceparent.trim()).matches()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_TRACEPARENT",
                    "traceparent header must follow non-zero W3C traceparent format");
        }
    }

    private static String requireIdempotencyKey(String raw) {
        String key = raw == null ? "" : raw.trim();
        if (key.length() < 4 || key.length() > 128) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_INVALID",
                    "Idempotency-Key header must be 4..128 characters");
        }
        return key;
    }

    private static String requireCurrency(String raw) {
        String c = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_CURRENCIES.contains(c)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "UNSUPPORTED_CURRENCY",
                    "currency must be one of TRY, EUR, AED");
        }
        return c;
    }

    private static String requireText(String raw, String code, String msg) {
        if (raw == null || raw.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, msg);
        }
        return raw.trim();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed serializing guest AFIR outbox JSON", ex);
        }
    }
}

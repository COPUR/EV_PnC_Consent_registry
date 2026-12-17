package com.evpnc.consent.registry.eudi;

import com.evpnc.consent.registry.outbox.OutboxEvent;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.shared.EvjListBounds;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Service managing EUDI Wallet PID contract onboarding bindings under eIDAS 2.0 ARF legal basis
 * ({@code EIDAS_2_ARF_PID_ONBOARDING}, strictly separate from GDPR consent; CON-38 / EV-14).
 */
@Service
public class EudiIdentityService {

    private static final String DEFAULT_TOPIC = "ev.consent.eudi-pid-changed.v1";
    private static final int MAX_IDEMPOTENCY_KEY_LEN = 200;
    private static final Set<String> ALLOWED_LOA = Set.of("HIGH", "SUBSTANTIAL");

    private final JdbcEudiIdentityRepository repo;
    private final NimbusSdJwtPidVerifier verifier;
    private final TenantScopeService tenantScopeService;
    private final OutboxRepository outboxRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String eudiTopic;
    private final int defaultPageSize;
    private final int maxListWindow;
    private final MeterRegistry meterRegistry;

    public EudiIdentityService(JdbcEudiIdentityRepository repo, NimbusSdJwtPidVerifier verifier,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock, String topic) {
        this(repo, verifier, tenantScopeService, outboxRepo, objectMapper, clock, topic,
                50, 200, Optional.empty());
    }

    @Autowired
    public EudiIdentityService(JdbcEudiIdentityRepository repo, NimbusSdJwtPidVerifier verifier,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock,
            @Value("${con.kafka.topic.eudi-pid-changed:" + DEFAULT_TOPIC + "}") String topic,
            @Value("${registry.evj.default-page-size:50}") int defaultPageSize,
            @Value("${registry.evj.max-list-window:200}") int maxListWindow,
            Optional<MeterRegistry> meterRegistry) {
        this.repo = repo;
        this.verifier = verifier;
        this.tenantScopeService = tenantScopeService;
        this.outboxRepo = outboxRepo;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.eudiTopic = (topic == null || topic.isBlank()) ? DEFAULT_TOPIC : topic.trim();
        this.defaultPageSize = defaultPageSize;
        this.maxListWindow = maxListWindow;
        this.meterRegistry = meterRegistry.orElse(null);
    }

    public TrustedPidIssuer registerIssuer(TenantId tenantId, PrincipalContext principal, RegisterIssuerCmd cmd) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        if (principal.role() != PrincipalRole.DPO && principal.role() != PrincipalRole.ADMIN) {
            throw new DomainException(ErrorKind.FORBIDDEN, "EUDI_ISSUER_ROLE_FORBIDDEN",
                    "Only DPO or ADMIN may register trusted EUDI PID issuers");
        }
        if (cmd == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "REQUEST_INVALID", "Issuer request required");
        }
        String issuerId = requireBounded(cmd.issuerId(), 128, "ISSUER_ID_MISSING", "issuerId 1..128 chars");
        String displayName = requireBounded(
                cmd.displayName(), 255, "DISPLAY_NAME_MISSING", "displayName 1..255 chars");
        String loa = requireBounded(cmd.assuranceLevel(), 32, "ASSURANCE_MISSING", "assuranceLevel required")
                .toUpperCase(Locale.ROOT);
        if (!ALLOWED_LOA.contains(loa)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "ASSURANCE_INVALID",
                    "assuranceLevel must be HIGH or SUBSTANTIAL");
        }
        String thumbprint = NimbusSdJwtPidVerifier.computeJwkThumbprint(cmd.publicJwkJson());
        boolean active = cmd.active() == null || cmd.active();
        return repo.inEudiLock(tenantId, () -> repo.saveIssuer(new TrustedPidIssuer(
                tenantId, issuerId, displayName, cmd.publicJwkJson().trim(),
                thumbprint, loa, active, clock.instant())));
    }

    public List<TrustedPidIssuer> listIssuers(TenantId tenantId, PrincipalContext principal) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        return repo.findIssuers(tenantId);
    }

    public BindResult bindIdentity(TenantId tenantId, PrincipalContext principal, String idempotencyKey,
            BindCmd cmd, String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        if (cmd == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "REQUEST_INVALID", "Bind request required");
        }
        String driverRef = requirePseudonymous(cmd.driverRef(), 128, "DRIVER_REF_MISSING", "driverRef 1..128");
        String emaid = requirePseudonymous(cmd.emaid(), 64, "EMAID_MISSING", "emaid 1..64");
        String nonce = requireBounded(cmd.nonce(), 128, "EUDI_NONCE_MISSING", "nonce 1..128");
        String presentation = requireBounded(
                cmd.sdJwtPresentation(), 16384, "EUDI_PRESENTATION_MISSING", "sdJwtPresentation required");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        tenantScopeService.assertPrincipalCanActForDriver(principal, driverRef);

        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        String scopedKey = "bind:" + cleanKey;
        String fp = sha256(String.join("|", driverRef, emaid, presentation, nonce,
                String.valueOf(cmd.mandateId())));

        BindTxResult outcome = repo.inEudiLock(tenantId, () -> {
            Optional<EudiIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different EUDI PID binding payload");
                }
                if (idem.get().rejected()) {
                    ErrorKind kind = idem.get().rejectionErrorKind() == null
                            ? ErrorKind.FORBIDDEN : ErrorKind.valueOf(idem.get().rejectionErrorKind());
                    return BindTxResult.rejected(idem.get().rejectionCode(), idem.get().rejectionMessage(), kind);
                }
                EudiPidBinding existing = repo.findBinding(tenantId, idem.get().bindingId()).orElseThrow(
                        () -> new DomainException(ErrorKind.NOT_FOUND, "EUDI_BINDING_NOT_FOUND", "Missing binding"));
                return BindTxResult.bound(toView(existing, traceparent), false);
            }

            Instant now = clock.instant();
            UUID bindingId = UUID.randomUUID();
            try {
                VerifiedPidPresentation verified = verifier.verify(
                        presentation, nonce, iss -> repo.findIssuer(tenantId, iss));
                EudiPidBinding binding = new EudiPidBinding(bindingId, tenantId, driverRef, emaid,
                        verified.issuerId(), verified.credentialHash(), verified.holderJwkThumbprint(),
                        verified.assuranceLevel(), verified.legalBasis(), EudiPidBindingStatus.BOUND, null,
                        cmd.mandateId(), null, null, now, now);
                repo.saveBinding(binding);
                repo.saveIdempotency(tenantId, new EudiIdempotencyEntity(
                        scopedKey, fp, bindingId, false, null, null, null, ""));
                enqueueEudiEvent(tenantId, binding, "EudiPidBound", correlationId, traceparent, now);
                return BindTxResult.bound(toView(binding, traceparent), true);
            } catch (DomainException ex) {
                EudiPidBinding rejected = new EudiPidBinding(bindingId, tenantId, driverRef, emaid,
                        "unverified", "sha256:" + sha256(presentation), "unverified", "UNKNOWN",
                        EudiLegalBasis.EIDAS_2_ARF_PID_ONBOARDING, EudiPidBindingStatus.REJECTED,
                        ex.getErrorCode(), cmd.mandateId(), null, null, now, now);
                repo.saveBinding(rejected);
                repo.saveIdempotency(tenantId, new EudiIdempotencyEntity(
                        scopedKey, fp, bindingId, true, ex.getErrorKind().name(),
                        ex.getErrorCode(), ex.getMessage(), ""));
                enqueueEudiEvent(tenantId, rejected, "EudiPidRejected", correlationId, traceparent, now);
                return BindTxResult.rejected(ex.getErrorCode(), ex.getMessage(), ex.getErrorKind());
            }
        });
        if (outcome.rejectedCode != null) {
            throw new DomainException(outcome.rejectedKind, outcome.rejectedCode, outcome.rejectedMessage);
        }
        return new BindResult(outcome.view, outcome.created);
    }

    public BindingView getBinding(TenantId tenantId, PrincipalContext principal, UUID bindingId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        EudiPidBinding binding = repo.findBinding(tenantId, bindingId).orElseThrow(
                () -> new DomainException(ErrorKind.NOT_FOUND, "EUDI_BINDING_NOT_FOUND",
                        "EUDI binding not found: " + bindingId));
        tenantScopeService.assertPrincipalCanActForDriver(principal, binding.driverRef());
        return toView(binding, null);
    }

    public List<BindingView> listBindings(TenantId tenantId, PrincipalContext principal, String driverRef) {
        return listBindings(tenantId, principal, driverRef, null, null);
    }

    public List<BindingView> listBindings(
            TenantId tenantId, PrincipalContext principal, String driverRef, Integer page, Integer size) {
        long started = System.nanoTime();
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        Pageable pageable = EvjListBounds.toPageRequest(page, size, defaultPageSize, maxListWindow);
        String effectiveDriver = driverRef;
        if (effectiveDriver != null && !effectiveDriver.isBlank()) {
            tenantScopeService.assertPrincipalCanActForDriver(principal, effectiveDriver.trim());
            effectiveDriver = effectiveDriver.trim();
        } else if (principal.role() == PrincipalRole.DRIVER) {
            effectiveDriver = principal.principalId();
        }
        List<BindingView> result = repo.findBindings(tenantId, effectiveDriver, pageable).stream()
                .map(b -> toView(b, null))
                .toList();
        EvjListBounds.recordListLatency(meterRegistry, "eudi_bindings", started);
        return result;
    }

    public BindingView revokeBinding(TenantId tenantId, PrincipalContext principal, UUID bindingId,
            String reason, String correlationId, String incomingTraceparent) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        return repo.inEudiLock(tenantId, () -> {
            EudiPidBinding existing = repo.findBinding(tenantId, bindingId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "EUDI_BINDING_NOT_FOUND",
                            "EUDI binding not found: " + bindingId));
            tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());
            Instant now = clock.instant();
            if (existing.status() == EudiPidBindingStatus.REVOKED) {
                return toView(existing, traceparent);
            }
            EudiPidBinding revoked = existing.revoke(reason, now);
            repo.saveBinding(revoked);
            enqueueEudiEvent(tenantId, revoked, "EudiPidRevoked", correlationId, traceparent, now);
            return toView(revoked, traceparent);
        });
    }

    private void enqueueEudiEvent(TenantId tenantId, EudiPidBinding binding, String eventType,
            String correlationId, String traceparent, Instant now) {
        if (outboxRepo == null) {
            return;
        }
        UUID eventId = UUID.randomUUID();
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "bindingId", binding.bindingId().toString(),
                "driverRef", binding.driverRef(),
                "emaid", binding.emaid(),
                "pidIssuerId", binding.pidIssuerId(),
                "pidCredentialHash", binding.pidCredentialHash(),
                "holderJwkThumbprint", binding.holderJwkThumbprint(),
                "assuranceLevel", binding.assuranceLevel(),
                "legalBasis", binding.legalBasis().name(),
                "dataclass", "pseudonymous",
                "status", binding.status().name(),
                "eventType", eventType,
                "rejectionReasonCode", binding.rejectionReasonCode());
        Map<String, String> headers = new LinkedHashMap<>();
        OutboxSupport.applyDefaultCloudEventHeaders(headers, eventId, eudiTopic, now,
                binding.bindingId(), traceparent, correlationId, binding.mandateId(), tenantId.value(), true);
        outboxRepo.insertIdempotent(OutboxEvent.pending(OutboxSupport.PRODUCER_CONSENT_REGISTRY, tenantId.value(),
                OutboxSupport.AGGREGATE_RIGHTS_REQUEST, binding.bindingId(), now.toEpochMilli(),
                binding.driverRef(), eventId, eventType, eudiTopic,
                tenantId.value() + ":" + binding.bindingId(),
                writeJson(payload), writeJson(headers), correlationId, traceparent, 0, now));
    }

    private BindingView toView(EudiPidBinding b, String traceparent) {
        return new BindingView(b.bindingId(), b.tenantId().value(), b.driverRef(), b.emaid(), b.pidIssuerId(),
                b.pidCredentialHash(), b.holderJwkThumbprint(), b.assuranceLevel(), b.legalBasis(), b.status(),
                b.rejectionReasonCode(), b.mandateId(), b.revokedAt(), b.revocationReason(),
                b.createdAt(), b.updatedAt(), traceparent);
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_MISSING",
                    "Idempotency-Key header is required");
        }
        String trimmed = key.trim();
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LEN) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "IDEMPOTENCY_KEY_TOO_LONG",
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LEN + " characters");
        }
        return trimmed;
    }

    private static String requirePseudonymous(String val, int maxLen, String code, String msg) {
        String trimmed = requireBounded(val, maxLen, code, msg);
        if (trimmed.contains("@")) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "RAW_PII_FORBIDDEN",
                    "Pseudonymous identifier required (email prohibited)");
        }
        return trimmed;
    }

    private static String requireBounded(String val, int maxLen, String code, String msg) {
        if (val == null || val.isBlank() || val.trim().length() > maxLen) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, msg);
        }
        return val.trim();
    }

    private static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed serializing EUDI JSON", ex);
        }
    }

    private record BindTxResult(
            BindingView view, boolean created, ErrorKind rejectedKind, String rejectedCode,
            String rejectedMessage) {

        static BindTxResult bound(BindingView v, boolean created) {
            return new BindTxResult(v, created, null, null, null);
        }

        static BindTxResult rejected(String code, String message) {
            return rejected(code, message, ErrorKind.FORBIDDEN);
        }

        static BindTxResult rejected(String code, String message, ErrorKind kind) {
            return new BindTxResult(null, false, kind == null ? ErrorKind.FORBIDDEN : kind, code, message);
        }
    }

    public record RegisterIssuerCmd(
            String issuerId, String displayName, String publicJwkJson, String assuranceLevel, Boolean active) {
    }

    public record BindCmd(
            String driverRef, String emaid, String sdJwtPresentation, String nonce, UUID mandateId) {
    }

    public record BindingView(UUID bindingId, String tenantId, String driverRef, String emaid, String pidIssuerId,
            String pidCredentialHash, String holderJwkThumbprint, String assuranceLevel,
            EudiLegalBasis legalBasis, EudiPidBindingStatus status, String rejectionReasonCode,
            UUID mandateId, Instant revokedAt, String revocationReason, Instant createdAt,
            Instant updatedAt, String traceparent) {
    }

    public record BindResult(BindingView binding, boolean created) {
    }
}

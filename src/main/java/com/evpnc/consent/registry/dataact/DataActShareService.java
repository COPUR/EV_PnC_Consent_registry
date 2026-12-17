package com.evpnc.consent.registry.dataact;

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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Service managing EU Data Act third-party vehicle/charging shares under explicit consent and
 * mandatory human confirmation per share (CON-37 / EV-13 / EV-J4).
 */
@Service
public class DataActShareService {

    private static final String DEFAULT_TOPIC = "ev.consent.data-act-share-changed.v1";
    private static final String DEFAULT_PURPOSE = "DATA_ACT_VEHICLE_CHARGING_SHARE";
    private static final int MAX_IDEMPOTENCY_KEY_LEN = 200;

    private final JdbcDataActShareRepository repo;
    private final GrantRepository grantRepo;
    private final SafeguardService safeguardService;
    private final CatalogueService catalogueService;
    private final TenantScopeService tenantScopeService;
    private final OutboxRepository outboxRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String dataActTopic;
    private final int defaultPageSize;
    private final int maxListWindow;
    private final MeterRegistry meterRegistry;

    public DataActShareService(JdbcDataActShareRepository repo, GrantRepository grantRepo,
            SafeguardService safeguardService, CatalogueService catalogueService,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo,
            ObjectMapper objectMapper, Clock clock) {
        this(repo, grantRepo, safeguardService, catalogueService, tenantScopeService, outboxRepo,
                objectMapper, clock, DEFAULT_TOPIC, 50, 200, Optional.empty());
    }

    public DataActShareService(JdbcDataActShareRepository repo, GrantRepository grantRepo,
            SafeguardService safeguardService, CatalogueService catalogueService,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo, ObjectMapper objectMapper,
            Clock clock, String topic) {
        this(repo, grantRepo, safeguardService, catalogueService, tenantScopeService, outboxRepo,
                objectMapper, clock, topic, 50, 200, Optional.empty());
    }

    @Autowired
    public DataActShareService(JdbcDataActShareRepository repo, GrantRepository grantRepo,
            SafeguardService safeguardService, CatalogueService catalogueService,
            TenantScopeService tenantScopeService, OutboxRepository outboxRepo, ObjectMapper objectMapper,
            Clock clock, @Value("${con.kafka.topic.data-act-share-changed:" + DEFAULT_TOPIC + "}") String topic,
            @Value("${registry.evj.default-page-size:50}") int defaultPageSize,
            @Value("${registry.evj.max-list-window:200}") int maxListWindow,
            Optional<MeterRegistry> meterRegistry) {
        this.repo = repo;
        this.grantRepo = grantRepo;
        this.safeguardService = safeguardService;
        this.catalogueService = catalogueService;
        this.tenantScopeService = tenantScopeService;
        this.outboxRepo = outboxRepo;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.dataActTopic = (topic == null || topic.isBlank()) ? DEFAULT_TOPIC : topic.trim();
        this.defaultPageSize = defaultPageSize;
        this.maxListWindow = maxListWindow;
        this.meterRegistry = meterRegistry.orElse(null);
    }

    public CreateShareResult createShare(TenantId tenantId, PrincipalContext principal, String idempotencyKey,
            CreateCommand cmd, String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        if (cmd == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "REQUEST_INVALID", "Share request required");
        }
        String driverRef = requireBounded(cmd.driverRef(), 128, "DRIVER_REF_MISSING", "driverRef must be 1..128");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        tenantScopeService.assertPrincipalCanActForDriver(principal, driverRef);

        String purposeCode = (cmd.purposeCode() == null || cmd.purposeCode().isBlank())
                ? DEFAULT_PURPOSE : cmd.purposeCode().trim().toUpperCase(Locale.ROOT);
        String recipientName = (cmd.recipientName() == null || cmd.recipientName().isBlank())
                ? cmd.recipientId() : cmd.recipientName().trim();
        Set<String> categories = DataActShare.validateCategories(cmd.dataCategories());
        Instant now = clock.instant();
        if (cmd.expiresAt() == null || !cmd.expiresAt().isAfter(now)) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "SHARE_EXPIRY_INVALID",
                    "expiresAt must be non-null and in the future");
        }
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        String scopedKey = "create:" + cleanKey;
        String fp = sha256(String.join("|", driverRef, normLower(cmd.vehicleId()), normLower(cmd.recipientId()),
                recipientName, normLower(cmd.hubId()), purposeCode, String.join(",", new TreeSet<>(categories)),
                String.valueOf(cmd.mandateId()), cmd.expiresAt().toString()));

        return repo.inDataActLock(tenantId, () -> {
            Optional<DataActIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different Data Act share payload");
                }
                DataActShare existing = repo.findShare(tenantId, idem.get().shareId()).orElseThrow(
                        () -> new DomainException(ErrorKind.NOT_FOUND, "DATA_ACT_SHARE_NOT_FOUND", "Missing share"));
                return new CreateShareResult(toView(existing, clock.instant(), traceparent), false);
            }
            Instant txNow = clock.instant();
            String normHub = normLower(cmd.hubId());
            ConsentGrant activeGrant = requireActiveConsentAndSafeguard(
                    tenantId, driverRef, normHub, purposeCode, txNow);
            if (!activeGrant.dataCategories().isEmpty() && !activeGrant.dataCategories().containsAll(categories)) {
                throw new DomainException(ErrorKind.FORBIDDEN, "DATA_ACT_CATEGORY_FORBIDDEN",
                        "Requested categories exceed active consent grant");
            }
            DataActShare share = new DataActShare(UUID.randomUUID(), tenantId, driverRef,
                    requireBounded(cmd.vehicleId(), 128, "VEHICLE_ID_MISSING", "vehicleId 1..128 chars"),
                    normLower(cmd.recipientId()), recipientName, normHub, purposeCode, activeGrant.grantId(),
                    cmd.mandateId(), categories, DataActShareStatus.PENDING_CONFIRMATION, false, null, null,
                    null, null, cmd.expiresAt(), txNow, txNow);
            repo.saveShare(share);
            repo.saveIdempotency(tenantId, scopedKey, fp, share.shareId(), "");
            enqueueShareEvent(tenantId, share, "DataActShareRequested", categories,
                    correlationId, traceparent, txNow);
            return new CreateShareResult(toView(share, txNow, traceparent), true);
        });
    }

    public ShareView getShare(TenantId tenantId, PrincipalContext principal, UUID shareId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        DataActShare share = repo.findShare(tenantId, shareId).orElseThrow(
                () -> new DomainException(ErrorKind.NOT_FOUND, "DATA_ACT_SHARE_NOT_FOUND",
                        "Data Act share not found: " + shareId));
        tenantScopeService.assertPrincipalCanActForDriver(principal, share.driverRef());
        return toView(share, clock.instant(), null);
    }

    public List<ShareView> listShares(TenantId tenantId, PrincipalContext principal, String driverRef) {
        return listShares(tenantId, principal, driverRef, null, null);
    }

    public List<ShareView> listShares(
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
        Instant now = clock.instant();
        List<ShareView> result = repo.findShares(tenantId, effectiveDriver, pageable).stream()
                .map(s -> toView(s, now, null))
                .toList();
        EvjListBounds.recordListLatency(meterRegistry, "data_act_shares", started);
        return result;
    }

    public ShareView confirmShare(TenantId tenantId, PrincipalContext principal, String idempotencyKey,
            UUID shareId, String channel, String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String normalizedChannel = (channel == null || channel.isBlank())
                ? "DRIVER_APP" : channel.trim().toUpperCase(Locale.ROOT);
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        String scopedKey = "confirm:" + shareId + ":" + cleanKey;
        String fp = sha256(shareId + "|" + normalizedChannel);

        return repo.inDataActLock(tenantId, () -> {
            DataActShare existing = repo.findShare(tenantId, shareId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "DATA_ACT_SHARE_NOT_FOUND",
                            "Data Act share not found: " + shareId));
            if (principal.role() != PrincipalRole.DRIVER || principal.principalId() == null
                    || principal.principalId().isBlank()) {
                throw new DomainException(ErrorKind.FORBIDDEN, "HUMAN_CONFIRMATION_REQUIRED",
                        "Explicit human DRIVER confirmation required for each Data Act share");
            }
            tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());

            Optional<DataActIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different confirm payload");
                }
                return toView(existing, clock.instant(), traceparent);
            }
            Instant now = clock.instant();
            requireActiveConsentAndSafeguard(
                    tenantId, existing.driverRef(), existing.hubId(), existing.purposeCode(), now);
            DataActShare confirmed = existing.confirmByHuman(principal.principalId(), now);
            repo.saveShare(confirmed);
            repo.saveIdempotency(tenantId, scopedKey, fp, shareId, "");
            if (!existing.humanConfirmed()) {
                enqueueShareEvent(tenantId, confirmed, "DataActShareActivated",
                        confirmed.dataCategories(), correlationId, traceparent, now);
            }
            return toView(confirmed, now, traceparent);
        });
    }

    public AccessResult accessShare(TenantId tenantId, PrincipalContext principal, String idempotencyKey,
            UUID shareId, AccessCommand cmd, String correlationId, String incomingTraceparent) {
        String cleanKey = requireKey(idempotencyKey);
        if (shareId == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "SHARE_ID_MISSING", "shareId required");
        }
        if (cmd == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "REQUEST_INVALID", "Access request required");
        }
        String normRecipient = requireBounded(
                cmd.recipientId(), 128, "RECIPIENT_ID_MISSING", "recipientId 1..128 chars")
                .toLowerCase(Locale.ROOT);
        Set<String> requested = (cmd.requestedCategories() == null || cmd.requestedCategories().isEmpty())
                ? Set.of() : DataActShare.validateCategories(cmd.requestedCategories());
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        String scopedKey = "access:" + shareId + ":" + cleanKey;
        String fp = sha256(String.join("|", shareId.toString(), normRecipient,
                String.join(",", new TreeSet<>(requested)), String.valueOf(cmd.mandateId())));

        return repo.inDataActLock(tenantId, () -> {
            DataActShare share = repo.findShare(tenantId, shareId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "DATA_ACT_SHARE_NOT_FOUND",
                            "Data Act share not found: " + shareId));
            tenantScopeService.assertPrincipalCanActForDriver(principal, share.driverRef());
            Instant now = clock.instant();
            Set<String> effectiveCats = validateAccessGates(
                    tenantId, share, normRecipient, cmd.mandateId(), requested, now);

            Optional<DataActIdempotencyEntity> idem = repo.findIdempotency(tenantId, scopedKey);
            if (idem.isPresent()) {
                if (!idem.get().fingerprint().equals(fp)) {
                    throw new DomainException(ErrorKind.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                            "Idempotency-Key already bound to a different Data Act access payload");
                }
                return readAccessResult(idem.get().responseJson()).asReplayed();
            }

            UUID accessId = UUID.randomUUID();
            repo.saveAccessLog(tenantId, new DataActAccessRecord(accessId, share.shareId(), normRecipient,
                    share.driverRef(), share.vehicleId(), share.grantId(), effectiveCats, traceparent, now));
            String vehicleRef = pseudonymousVehicleRef(share.vehicleId());
            Map<String, Object> pkg = buildPseudonymousPackage(share, vehicleRef, effectiveCats, now);
            AccessResult result = new AccessResult(accessId, share.shareId(), share.driverRef(),
                    vehicleRef, normRecipient, share.grantId(), effectiveCats, false,
                    traceparent, now, pkg);
            repo.saveIdempotency(tenantId, scopedKey, fp, share.shareId(), writeAccessResult(result));
            enqueueShareEvent(tenantId, share, "DataActShareAccessed", effectiveCats,
                    correlationId, traceparent, now);
            return result;
        });
    }

    public ShareView revokeShare(TenantId tenantId, PrincipalContext principal, UUID shareId,
            String reason, String correlationId, String incomingTraceparent) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(incomingTraceparent);
        return repo.inDataActLock(tenantId, () -> {
            DataActShare existing = repo.findShare(tenantId, shareId).orElseThrow(
                    () -> new DomainException(ErrorKind.NOT_FOUND, "DATA_ACT_SHARE_NOT_FOUND",
                            "Data Act share not found: " + shareId));
            tenantScopeService.assertPrincipalCanActForDriver(principal, existing.driverRef());
            Instant now = clock.instant();
            if (existing.status() == DataActShareStatus.REVOKED) {
                return toView(existing, now, traceparent);
            }
            DataActShare revoked = existing.revoke(reason, now);
            repo.saveShare(revoked);
            enqueueShareEvent(tenantId, revoked, "DataActShareRevoked",
                    revoked.dataCategories(), correlationId, traceparent, now);
            return toView(revoked, now, traceparent);
        });
    }

    private Set<String> validateAccessGates(TenantId tenantId, DataActShare share, String normRecipient,
            UUID cmdMandateId, Set<String> requested, Instant now) {
        if (!share.humanConfirmed() || share.status() == DataActShareStatus.PENDING_CONFIRMATION) {
            throw new DomainException(ErrorKind.FORBIDDEN, "HUMAN_CONFIRMATION_REQUIRED",
                    "Share awaits explicit human driver confirmation");
        }
        if (share.status() == DataActShareStatus.REVOKED) {
            throw new DomainException(ErrorKind.FORBIDDEN, "DATA_ACT_SHARE_REVOKED",
                    "Data Act share has been revoked");
        }
        if (!now.isBefore(share.expiresAt())) {
            throw new DomainException(ErrorKind.FORBIDDEN, "DATA_ACT_SHARE_EXPIRED",
                    "Data Act share has expired");
        }
        if (share.mandateId() != null && !Objects.equals(share.mandateId(), cmdMandateId)) {
            throw new DomainException(ErrorKind.FORBIDDEN, "MANDATE_MISMATCH",
                    "Mandate ID does not match authorized Data Act share mandate");
        }
        if (!share.recipientId().equals(normRecipient)) {
            throw new DomainException(ErrorKind.FORBIDDEN, "DATA_ACT_RECIPIENT_FORBIDDEN",
                    "Recipient not authorized for share: " + normRecipient);
        }
        Set<String> effectiveCats = requested.isEmpty() ? share.dataCategories() : requested;
        if (!share.dataCategories().containsAll(effectiveCats)) {
            throw new DomainException(ErrorKind.FORBIDDEN, "DATA_ACT_CATEGORY_FORBIDDEN",
                    "Requested categories exceed share scope");
        }
        ConsentGrant activeGrant = requireActiveConsentAndSafeguard(
                tenantId, share.driverRef(), share.hubId(), share.purposeCode(), now);
        if (!activeGrant.grantId().equals(share.grantId())) {
            throw new DomainException(ErrorKind.FORBIDDEN, "CONSENT_NOT_ACTIVE",
                    "Original Data Act consent grant is no longer active");
        }
        return effectiveCats;
    }

    private ConsentGrant requireActiveConsentAndSafeguard(
            TenantId tenantId, String driverRef, String hubId, String purposeCode, Instant now) {
        RoamingHub hub = catalogueService.findHub(tenantId, hubId).filter(RoamingHub::active).orElseThrow(
                () -> new DomainException(ErrorKind.FORBIDDEN, "HUB_NOT_ACTIVE",
                        "Active hub required for " + hubId));
        SafeguardService.SafeguardAssessment sg = safeguardService.evaluateHubSafeguard(tenantId, hub, now);
        if (!sg.isValid()) {
            throw new DomainException(ErrorKind.FORBIDDEN,
                    sg.failureCode() == null ? "SAFEGUARD_INVALID" : sg.failureCode(), sg.failureDetail());
        }
        return grantRepo.findByTenantDriverHubPurpose(tenantId, driverRef, hubId, purposeCode).stream()
                .filter(g -> g.effectiveStatusAt(now) == GrantStatus.ACTIVE)
                .findFirst()
                .orElseThrow(() -> new DomainException(ErrorKind.FORBIDDEN, "CONSENT_NOT_ACTIVE",
                        "Active driver consent required for " + hubId + " and " + purposeCode));
    }

    private void enqueueShareEvent(TenantId tenantId, DataActShare share, String eventType,
            Set<String> categories, String correlationId, String traceparent, Instant now) {
        if (outboxRepo == null) {
            return;
        }
        UUID eventId = UUID.randomUUID();
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "shareId", share.shareId().toString(),
                "driverRef", share.driverRef(),
                "vehicleRef", pseudonymousVehicleRef(share.vehicleId()),
                "recipientId", share.recipientId(),
                "grantId", share.grantId().toString(),
                "status", share.effectiveStatusAt(now).name(),
                "eventType", eventType,
                "dataCategories", categories);
        Map<String, String> headers = new LinkedHashMap<>();
        OutboxSupport.applyDefaultCloudEventHeaders(headers, eventId, dataActTopic, now,
                share.shareId(), traceparent, correlationId, share.mandateId(), tenantId.value(), true);
        outboxRepo.insertIdempotent(OutboxEvent.pending(OutboxSupport.PRODUCER_CONSENT_REGISTRY, tenantId.value(),
                OutboxSupport.AGGREGATE_RIGHTS_REQUEST, share.shareId(), now.toEpochMilli(), share.driverRef(),
                eventId, eventType, dataActTopic, tenantId.value() + ":" + share.shareId(),
                writeJson(payload), writeJson(headers), correlationId, traceparent, 0, now));
    }

    private Map<String, Object> buildPseudonymousPackage(
            DataActShare share, String vehicleRef, Set<String> categories, Instant now) {
        Map<String, Object> pkg = new LinkedHashMap<>();
        pkg.put("pseudonymousVehicleRef", vehicleRef);
        pkg.put("pseudonymousDriverRef", share.driverRef());
        pkg.put("regulation", "EU-2023-2854-DATA-ACT");
        pkg.put("generatedAt", now.toString());
        pkg.put("categories", categories);
        return pkg;
    }

    private static String pseudonymousVehicleRef(String vehicleId) {
        return "vref-" + sha256(vehicleId).substring(0, 12);
    }

    private ShareView toView(DataActShare share, Instant at, String traceparent) {
        return new ShareView(share.shareId(), share.tenantId().value(), share.driverRef(), share.vehicleId(),
                share.recipientId(), share.recipientName(), share.hubId(), share.purposeCode(), share.grantId(),
                share.mandateId(), share.dataCategories(), share.effectiveStatusAt(at), share.humanConfirmed(),
                share.confirmedBy(), share.confirmedAt(), share.revokedAt(), share.revocationReason(),
                share.expiresAt(), share.createdAt(), share.updatedAt(), traceparent);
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

    private static String requireBounded(String value, int maxLen, String code, String message) {
        if (value == null || value.isBlank() || value.trim().length() > maxLen) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, message);
        }
        return value.trim();
    }

    private static String normLower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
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
            throw new IllegalStateException("Failed serializing Data Act JSON", ex);
        }
    }

    private String writeAccessResult(AccessResult result) {
        return writeJson(result);
    }

    private AccessResult readAccessResult(String json) {
        try {
            return objectMapper.readValue(json, AccessResult.class);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed deserializing Data Act access result", ex);
        }
    }

    public record CreateCommand(String driverRef, String vehicleId, String recipientId, String recipientName,
            String hubId, String purposeCode, Set<String> dataCategories, UUID mandateId, Instant expiresAt) {
    }

    public record AccessCommand(String recipientId, Set<String> requestedCategories, UUID mandateId) {
    }

    public record ShareView(UUID shareId, String tenantId, String driverRef, String vehicleId, String recipientId,
            String recipientName, String hubId, String purposeCode, UUID grantId, UUID mandateId,
            Set<String> dataCategories, DataActShareStatus status, boolean humanConfirmed, String confirmedBy,
            Instant confirmedAt, Instant revokedAt, String revocationReason, Instant expiresAt, Instant createdAt,
            Instant updatedAt, String traceparent) {
    }

    public record CreateShareResult(ShareView share, boolean created) {
    }

    public record AccessResult(UUID accessId, UUID shareId, String driverRef, String vehicleRef, String recipientId,
            UUID grantId, Set<String> grantedCategories, boolean replayed, String traceparent,
            Instant accessedAt, Map<String, Object> payload) {

        AccessResult asReplayed() {
            return new AccessResult(accessId, shareId, driverRef, vehicleRef, recipientId, grantId,
                    grantedCategories, true, traceparent, accessedAt, payload);
        }
    }
}

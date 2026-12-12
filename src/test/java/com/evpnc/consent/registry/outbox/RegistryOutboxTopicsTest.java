package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.grants.CollectionMethod;
import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.RevocationReasonCode;
import com.evpnc.consent.registry.notices.ConsentNotice;
import com.evpnc.consent.registry.notices.NoticeService;
import com.evpnc.consent.registry.rights.RightType;
import com.evpnc.consent.registry.rights.RightsRequest;
import com.evpnc.consent.registry.rights.RightsRequestStatus;
import com.evpnc.consent.registry.rights.RightsService;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardRecord;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class RegistryOutboxTopicsTest {

    @Autowired private TenantScopeService tenantScopeService;
    @Autowired private CatalogueService catalogueService;
    @Autowired private SafeguardService safeguardService;
    @Autowired private NoticeService noticeService;
    @Autowired private GrantService grantService;
    @Autowired private RightsService rightsService;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void derivesDeterministicIdsSupportsNonGrantHeadersAndLoadsV2Migration() {
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        Instant ts = Instant.parse("2026-12-12T00:10:00Z");

        assertThat(DeterministicEventId.forGrantEventLogged("TR-01", id, 1, "GrantCreated"))
                .isEqualTo(DeterministicEventId.forGrantEventLogged("tr-01", id, 1, "GrantCreated"));
        assertThat(DeterministicEventId.forSafeguardChanged("TR-01", id, "active", ts))
                .isEqualTo(DeterministicEventId.forSafeguardChanged("tr-01", id, "ACTIVE", ts));
        assertThat(DeterministicEventId.forNoticePublished("TR-01", id, "v1.0", "active"))
                .isEqualTo(DeterministicEventId.forNoticePublished("tr-01", id, "v1.0", "ACTIVE"));
        assertThat(DeterministicEventId.forRightsRequestChanged("TR-01", id, 1, "open"))
                .isEqualTo(DeterministicEventId.forRightsRequestChanged("tr-01", id, 1, "OPEN"));

        assertThatThrownBy(() -> DeterministicEventId.forGrantEventLogged(" ", id, 1, "GrantCreated"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.forSafeguardChanged("tr-01", id, "ACTIVE", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DeterministicEventId.forNoticePublished("tr-01", id, " ", "ACTIVE"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.forRightsRequestChanged("tr-01", id, 0, "OPEN"))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, String> headers = new LinkedHashMap<>();
        OutboxSupport.applyDefaultCloudEventHeaders(
                headers, id, "ev.consent.safeguard-changed.v1", ts, id,
                "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01", "corr-1", null, "tr-01", true);
        assertThat(headers).containsEntry("ce_type", "ev.consent.safeguard-changed.v1");
        assertThat(headers).doesNotContainKey("mandateid");

        List<String> v2Statements = OutboxSchemaMigrationRunner.loadStatements(
                OutboxSchemaMigrationRunner.V2_SCRIPT);
        assertThat(String.join("\n", v2Statements))
                .contains(OutboxSupport.AGGREGATE_SAFEGUARD)
                .contains(OutboxSupport.AGGREGATE_CONSENT_NOTICE)
                .contains(OutboxSupport.AGGREGATE_RIGHTS_REQUEST);
    }

    @Test
    void stagesOutboxEventsForGrantLoggedSafeguardNoticeAndRightsLifecycle() throws Exception {
        String tenantRaw = "con31-" + UUID.randomUUID().toString().substring(0, 8);
        TenantId tenantId = TenantId.of(tenantRaw);
        tenantScopeService.registerTenant(tenantId, "CON-31 Outbox Tenant");
        PrincipalContext dpo = new PrincipalContext(tenantId, "dpo-con31", PrincipalRole.DPO);
        PrincipalContext admin = new PrincipalContext(tenantId, "admin-con31", PrincipalRole.ADMIN);

        catalogueService.registerHub(tenantId, "hubject", "Hubject", "DE", true);
        catalogueService.registerPurpose(
                tenantId,
                "ROAMING_TOKEN_SYNC",
                "Roaming Token Sync",
                "Sync EV PnC tokens",
                Set.of("TOKEN_UID", "EMAID_CONTRACT_REF"),
                "EXPLICIT_CONSENT",
                "v1.0",
                "sha256-init",
                true);

        // 1. Safeguard registered & revoked -> ev.consent.safeguard-changed.v1
        SafeguardRecord sg = safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId, "hubject", "DE", SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "KVKK-SCC-2026-CON31", SafeguardStatus.ACTIVE, null, null, null, null));
        List<OutboxEvent> sgEvents = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.safeguard-changed.v1", List.of(), null, null, 20);
        assertThat(sgEvents).hasSize(1);
        OutboxEvent sgRegistered = sgEvents.getFirst();
        assertThat(sgRegistered.aggregateType()).isEqualTo(OutboxSupport.AGGREGATE_SAFEGUARD);
        assertThat(sgRegistered.eventType()).isEqualTo("SafeguardRegistered");
        JsonNode sgPayload = objectMapper.readTree(sgRegistered.payloadJson());
        assertThat(sgPayload.get("safeguardId").asString()).isEqualTo(sg.safeguardId().toString());
        assertThat(sgPayload.get("destinationCountry").asString()).isEqualTo("DE");
        assertThat(sgPayload.get("mechanism").asString()).isEqualTo("KVKK_STANDARD_CONTRACT");
        assertThat(sgPayload.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(sgPayload.get("boardNotificationRef").asString()).isEqualTo("KVKK-SCC-2026-CON31");
        assertThat(sgPayload.get("version").asLong()).isGreaterThanOrEqualTo(1L);

        // 2. Notice published & withdrawn -> ev.consent.notice-published.v1
        NoticeService.PublishNoticeResult pubRes = noticeService.publishNotice(new NoticeService.PublishNoticeCommand(
                tenantId, dpo, "ROAMING_TOKEN_SYNC", "v2.0", "en",
                "Roaming Notice", "Explicit notice text", null, "pub-" + tenantRaw));
        ConsentNotice notice = pubRes.notice();
        noticeService.withdrawNotice(tenantId, admin, notice.noticeId());
        List<OutboxEvent> noticeEvents = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.notice-published.v1", List.of(), null, null, 20);
        assertThat(noticeEvents).hasSize(2);
        assertThat(noticeEvents.stream().map(OutboxEvent::eventType))
                .containsExactly("NoticePublished", "NoticeWithdrawn");
        assertThat(noticeEvents.getFirst().aggregateType()).isEqualTo(OutboxSupport.AGGREGATE_CONSENT_NOTICE);
        JsonNode noticeJson = objectMapper.readTree(noticeEvents.getFirst().payloadJson());
        assertThat(noticeJson.get("noticeId").asString()).isEqualTo(notice.noticeId().toString());
        assertThat(noticeJson.get("noticeVersion").asString()).isEqualTo("v2.0");
        assertThat(noticeJson.get("language").asString()).isEqualTo("en");
        assertThat(noticeJson.get("contentHash").asString()).isEqualTo(notice.contentHash());

        // 3. Grant created & resolved via RightsRequest -> grant-event-logged & rights-request-changed
        String driver = "drv-con31-01";
        PrincipalContext driverPrincipal = new PrincipalContext(tenantId, driver, PrincipalRole.DRIVER);
        GrantService.CreateGrantResult grantRes = grantService.createGrant(new GrantService.CreateGrantCommand(
                tenantId, driverPrincipal, driver, "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("TOKEN_UID"), ConsentSource.MOBILE_APP, CollectionMethod.IN_APP_EXPLICIT,
                "en", "v1.0", "sha256-init", null, "gr-" + tenantRaw));
        ConsentGrant grant = grantRes.grant();

        RightsService.SubmitRightsRequestResult reqRes = rightsService.submitRequest(
                new RightsService.SubmitRightsRequestCommand(
                        tenantId, driverPrincipal, driver, RightType.WITHDRAWAL,
                        Set.of(grant.grantId()), "Withdraw roaming consent", "en",
                        ConsentSource.MOBILE_APP, "rr-sub-" + tenantRaw));
        RightsRequest req = rightsService.resolveRequest(new RightsService.ResolveRightsRequestCommand(
                tenantId, dpo, reqRes.request().requestId(), RightsRequestStatus.RESOLVED,
                "Revoked active grant", "rr-res-" + tenantRaw, "corr-rr-1"));
        assertThat(req.revokedGrantIds()).containsExactly(grant.grantId());

        List<OutboxEvent> grantLogged = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.grant-event-logged.v1", List.of(), null, driver, 20);
        assertThat(grantLogged).hasSize(2);
        assertThat(grantLogged.stream().map(OutboxEvent::eventType))
                .containsExactly("GrantCreated", "GrantRevoked");
        assertThat(objectMapper.readTree(grantLogged.get(1).headersJson()).has("mandateid")).isTrue();
        assertThat(objectMapper.readTree(grantLogged.get(1).payloadJson()).get("reasonCode").asString())
                .isEqualTo(RevocationReasonCode.USER_WITHDREW_CONSENT.name());

        List<OutboxEvent> rightsEvents = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.rights-request-changed.v1", List.of(), null, driver, 20);
        assertThat(rightsEvents).hasSize(2);
        assertThat(rightsEvents.stream().map(OutboxEvent::eventType))
                .containsExactly("RightsRequestSubmitted", "RightsRequestUpdated");
        assertThat(rightsEvents.getFirst().aggregateType()).isEqualTo(OutboxSupport.AGGREGATE_RIGHTS_REQUEST);
        assertThat(objectMapper.readTree(rightsEvents.get(1).payloadJson()).get("status").asString())
                .isEqualTo("RESOLVED");

        // 4. Safeguard revoke emits second safeguard-changed event
        safeguardService.revokeSafeguard(tenantId, "hubject");
        List<OutboxEvent> sgAfterRevoke = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.safeguard-changed.v1", List.of(), null, null, 20);
        assertThat(sgAfterRevoke).hasSize(2);
        assertThat(sgAfterRevoke.get(1).eventType()).isEqualTo("SafeguardRevoked");
    }
}

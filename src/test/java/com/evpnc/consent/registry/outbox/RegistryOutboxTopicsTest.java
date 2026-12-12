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
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringSerializer;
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
    void derivesRfc9562IdsOmitsMandateIdForNonGrantsAndRunsV1PlusV2Migrations() {
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        Instant ts = Instant.parse("2026-12-12T00:10:00Z");

        UUID grantLoggedId = DeterministicEventId.forGrantEventLogged("TR-01", id, 1, "GrantCreated");
        UUID safeguardId = DeterministicEventId.forSafeguardChanged("TR-01", id, 1, "active");
        UUID noticeId = DeterministicEventId.forNoticePublished("TR-01", id, "v1.0", "active");
        UUID rightsId = DeterministicEventId.forRightsRequestChanged("TR-01", id, 1, "open");

        assertThat(grantLoggedId).isEqualTo(
                DeterministicEventId.forGrantEventLogged("tr-01", id, 1, "GrantCreated"));
        assertThat(safeguardId).isEqualTo(
                DeterministicEventId.forSafeguardChanged("tr-01", id, 1, "ACTIVE"));
        assertThat(safeguardId).isNotEqualTo(
                DeterministicEventId.forSafeguardChanged("tr-01", id, 2, "ACTIVE"));
        assertThat(noticeId).isEqualTo(
                DeterministicEventId.forNoticePublished("tr-01", id, "v1.0", "ACTIVE"));
        assertThat(rightsId).isEqualTo(
                DeterministicEventId.forRightsRequestChanged("tr-01", id, 1, "OPEN"));

        for (UUID generated : List.of(grantLoggedId, safeguardId, noticeId, rightsId)) {
            assertThat(generated.version()).isEqualTo(8);
            assertThat(generated.variant()).isEqualTo(2);
        }

        assertThatThrownBy(() -> DeterministicEventId.forGrantEventLogged(" ", id, 1, "GrantCreated"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.forSafeguardChanged("tr-01", id, 0, "ACTIVE"))
                .isInstanceOf(IllegalArgumentException.class);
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

        List<String> executedSql = new ArrayList<>();
        OutboxSchemaMigrationRunner.migrateAll(capturingDataSource(executedSql));
        assertThat(executedSql).hasSize(12);
        assertThat(String.join("\n", executedSql))
                .contains(OutboxSupport.AGGREGATE_SAFEGUARD)
                .contains(OutboxSupport.AGGREGATE_CONSENT_NOTICE)
                .contains(OutboxSupport.AGGREGATE_RIGHTS_REQUEST);

        // KafkaOutboxPublisher keeps mandateid for CONSENT_GRANT only, omitting it for non-grant aggregates.
        MockProducer<String, String> mockProducer = new MockProducer<>(
                true, null, new StringSerializer(), new StringSerializer());
        try (KafkaOutboxPublisher publisher = new KafkaOutboxPublisher(
                objectMapper, "kafka:9092", "cid", 800, 700, 1000, 700, () -> mockProducer, null)) {
            publisher.publish(OutboxEvent.pending(
                    OutboxSupport.PRODUCER_CONSENT_REGISTRY, "tr-01", OutboxSupport.AGGREGATE_CONSENT_GRANT,
                    id, 1L, "drv", UUID.randomUUID(), "GrantCreated", "ev.consent.grant-event-logged.v1",
                    "tr-01:" + id, "{}", "{}", "corr-1", null, 0, ts));
            publisher.publish(OutboxEvent.pending(
                    OutboxSupport.PRODUCER_CONSENT_REGISTRY, "tr-01", OutboxSupport.AGGREGATE_SAFEGUARD,
                    UUID.randomUUID(), 1L, null, UUID.randomUUID(), "SafeguardRegistered",
                    "ev.consent.safeguard-changed.v1", "tr-01:hubject", "{}", "{}", "corr-2", null, 0, ts));
            publisher.publish(OutboxEvent.pending(
                    OutboxSupport.PRODUCER_CONSENT_REGISTRY, "tr-01", OutboxSupport.AGGREGATE_CONSENT_NOTICE,
                    UUID.randomUUID(), 1L, null, UUID.randomUUID(), "NoticePublished",
                    "ev.consent.notice-published.v1", "tr-01:p:en", "{}", "{}", "corr-3", null, 0, ts));
            publisher.publish(OutboxEvent.pending(
                    OutboxSupport.PRODUCER_CONSENT_REGISTRY, "tr-01", OutboxSupport.AGGREGATE_RIGHTS_REQUEST,
                    UUID.randomUUID(), 1L, "drv", UUID.randomUUID(), "RightsRequestSubmitted",
                    "ev.consent.rights-request-changed.v1", "tr-01:rr", "{}", "{}", "corr-4", null, 0, ts));
        }
        assertThat(mockProducer.history()).hasSize(4);
        assertThat(mockProducer.history().get(0).headers().lastHeader("mandateid")).isNotNull();
        assertThat(mockProducer.history().get(1).headers().lastHeader("mandateid")).isNull();
        assertThat(mockProducer.history().get(2).headers().lastHeader("mandateid")).isNull();
        assertThat(mockProducer.history().get(3).headers().lastHeader("mandateid")).isNull();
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

        // 1. Safeguard PENDING (v1) -> ACTIVE (v2) emits PENDING_NOTIFICATION + monotonic versions.
        SafeguardRecord sgPending = safeguardService.registerSafeguard(
                new SafeguardService.RegisterSafeguardCommand(
                        tenantId, "hubject", "DE", SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                        "KVKK-SCC-2026-CON31", SafeguardStatus.PENDING, null, null, null, null));
        SafeguardRecord sgActive = safeguardService.registerSafeguard(
                new SafeguardService.RegisterSafeguardCommand(
                        tenantId, "hubject", "DE", SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                        "KVKK-SCC-2026-CON31", SafeguardStatus.ACTIVE, null, null, null, null));
        assertThat(sgActive.safeguardId()).isEqualTo(sgPending.safeguardId());
        assertThat(sgPending.version()).isEqualTo(1);
        assertThat(sgActive.version()).isEqualTo(2);

        List<OutboxEvent> sgEvents = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.safeguard-changed.v1", List.of(), null, null, 20);
        assertThat(sgEvents).hasSize(2);
        JsonNode sgPendingPayload = objectMapper.readTree(sgEvents.get(0).payloadJson());
        JsonNode sgActivePayload = objectMapper.readTree(sgEvents.get(1).payloadJson());
        assertThat(sgPendingPayload.get("status").asString()).isEqualTo("PENDING_NOTIFICATION");
        assertThat(sgPendingPayload.get("version").asLong()).isEqualTo(1L);
        assertThat(sgActivePayload.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(sgActivePayload.get("version").asLong()).isEqualTo(2L);
        assertThat(sgActivePayload.get("boardNotificationRef").asString()).isEqualTo("KVKK-SCC-2026-CON31");

        // 2. Notice published (v2.0), superseded by v2.1, then v2.1 withdrawn -> ev.consent.notice-published.v1
        ConsentNotice noticeV20 = noticeService.publishNotice(new NoticeService.PublishNoticeCommand(
                tenantId, dpo, "ROAMING_TOKEN_SYNC", "v2.0", "en",
                "Roaming Notice", "Explicit notice text v2.0", null, "pub20-" + tenantRaw)).notice();
        ConsentNotice noticeV21 = noticeService.publishNotice(new NoticeService.PublishNoticeCommand(
                tenantId, dpo, "ROAMING_TOKEN_SYNC", "v2.1", "en",
                "Roaming Notice", "Explicit notice text v2.1", null, "pub21-" + tenantRaw)).notice();
        noticeService.withdrawNotice(tenantId, admin, noticeV21.noticeId());
        List<OutboxEvent> noticeEvents = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.notice-published.v1", List.of(), null, null, 20);
        assertThat(noticeEvents).hasSize(4);
        assertThat(noticeEvents.stream().map(OutboxEvent::eventType))
                .containsExactly("NoticePublished", "NoticeSuperseded", "NoticePublished", "NoticeWithdrawn");
        assertThat(noticeEvents.getFirst().aggregateType()).isEqualTo(OutboxSupport.AGGREGATE_CONSENT_NOTICE);
        JsonNode noticeJson = objectMapper.readTree(noticeEvents.getFirst().payloadJson());
        assertThat(noticeJson.get("noticeId").asString()).isEqualTo(noticeV20.noticeId().toString());
        assertThat(noticeJson.get("noticeVersion").asString()).isEqualTo("v2.0");
        assertThat(noticeJson.get("language").asString()).isEqualTo("en");
        assertThat(noticeJson.get("contentHash").asString()).isEqualTo(noticeV20.contentHash());

        // 3. Grant created & resolved via RightsRequest -> grant-event-logged & rights-request-changed
        String driver = "drv-con31-01";
        PrincipalContext driverPrincipal = new PrincipalContext(tenantId, driver, PrincipalRole.DRIVER);
        ConsentGrant grant = grantService.createGrant(new GrantService.CreateGrantCommand(
                tenantId, driverPrincipal, driver, "hubject", "ROAMING_TOKEN_SYNC",
                Set.of("TOKEN_UID"), ConsentSource.MOBILE_APP, CollectionMethod.IN_APP_EXPLICIT,
                "en", "v1.0", "sha256-init", null, "gr-" + tenantRaw)).grant();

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

        // 4. Safeguard revoke (v3) & reactivate (v4) emit distinct monotonic versions without collision.
        SafeguardRecord sgRevoked = safeguardService.revokeSafeguard(tenantId, "hubject");
        SafeguardRecord sgReactivated = safeguardService.registerSafeguard(
                new SafeguardService.RegisterSafeguardCommand(
                        tenantId, "hubject", "DE", SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                        "KVKK-SCC-2026-CON31", SafeguardStatus.ACTIVE, null, null, null, null));
        assertThat(sgRevoked.version()).isEqualTo(3);
        assertThat(sgReactivated.version()).isEqualTo(4);
        List<OutboxEvent> sgAll = outboxRepository.findEvents(
                tenantRaw, List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                "ev.consent.safeguard-changed.v1", List.of(), null, null, 20);
        assertThat(sgAll).hasSize(4);
        assertThat(sgAll.stream().map(OutboxEvent::aggregateVersion)).containsExactly(1L, 2L, 3L, 4L);
        assertThat(sgAll.get(2).eventType()).isEqualTo("SafeguardRevoked");
        assertThat(sgAll.get(3).eventType()).isEqualTo("SafeguardRegistered");
    }

    private static DataSource capturingDataSource(List<String> executedSql) {
        Statement stmt = (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[] {Statement.class},
                (proxy, method, args) -> {
                    if ("execute".equals(method.getName()) && args != null && args.length == 1) {
                        executedSql.add(String.valueOf(args[0]));
                        return Boolean.TRUE;
                    }
                    return null;
                });
        Connection conn = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAutoCommit" -> Boolean.TRUE;
                    case "createStatement" -> stmt;
                    default -> null;
                });
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> "getConnection".equals(method.getName()) ? conn : null);
    }
}

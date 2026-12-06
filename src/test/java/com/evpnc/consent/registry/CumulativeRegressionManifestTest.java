package com.evpnc.consent.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Verifies the cumulative MVP-2 regression manifest includes all inherited MVP-1 and MVP-2 checks.
 */
class CumulativeRegressionManifestTest {

    @Test
    void manifestDocumentsAllInheritedAndMvp2SuitesAsPassing() throws IOException {
        Path manifest = Path.of("regression/MVP-2.manifest");
        assertThat(Files.exists(manifest)).isTrue();
        List<String> lines = Files.readAllLines(manifest, StandardCharsets.UTF_8);
        String body = String.join("\n", lines);

        for (String required : List.of(
                "EV-J1",
                "CON-P0-PLAYWRIGHT",
                "EV-J2-REVOKE",
                "SmokeTest | PASS",
                "DecisionProjectionBridgeIntegrationTest | PASS",
                "GrantLifecycleIntegrationTest | PASS",
                "PropagationIntegrationTest | PASS",
                "PropagationMultiPartnerIntegrationTest | PASS",
                "HttpPropagationDispatcherTest | PASS",
                "BearerJwtAuthFilterTest | PASS",
                "MultiTenantIsolationIntegrationTest | PASS",
                "RightsIntegrationTest | PASS")) {
            assertThat(body).contains(required);
        }
        assertThat(body).doesNotContain("| FAIL").doesNotContain("| SKIP");
    }

    @Test
    void mvp3ManifestDocumentsAllInheritedMvp1Mvp2AndMvp3SuitesAsPassing() throws IOException {
        Path manifest = Path.of("regression/MVP-3.manifest");
        assertThat(Files.exists(manifest)).isTrue();
        String body = Files.readString(manifest, StandardCharsets.UTF_8);
        for (String required : List.of("[mvp]", "[mvp2]", "[mvp3]", "EV-J1", "CON-P0-PLAYWRIGHT", "EV-J2-REVOKE",
                "EV-J3-OUTBOX", "EV-J3-GHERKIN", "SmokeTest | PASS", "DecisionProjectionBridgeIntegrationTest | PASS",
                "GrantLifecycleIntegrationTest | PASS", "PropagationIntegrationTest | PASS",
                "PropagationMultiPartnerIntegrationTest | PASS", "HttpPropagationDispatcherTest | PASS",
                "BearerJwtAuthFilterTest | PASS", "MultiTenantIsolationIntegrationTest | PASS",
                "CumulativeRegressionManifestTest | PASS", "DeterministicEventIdTest | PASS",
                "InMemoryOutboxRepositoryTest | PASS", "PostgresOutboxRepositoryTest | PASS",
                "KafkaOutboxPublisherTest | PASS", "OutboxRelayServiceTest | PASS", "OutboxControllerTest | PASS")) {
            assertThat(body).contains(required);
        }
        assertThat(body).doesNotContain("| FAIL").doesNotContain("| SKIP");
    }
}

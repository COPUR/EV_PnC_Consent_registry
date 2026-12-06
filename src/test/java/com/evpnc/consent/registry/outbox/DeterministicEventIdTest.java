package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeterministicEventIdTest {

    @Test
    void derivesDeterministicRfc9562UuidV8ForGrantAndPropagationEvents() {
        UUID gid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID tid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        UUID gLower = DeterministicEventId.forGrantChanged("tr-evpnc-emsp-01", gid, 2, "revoked");
        assertThat(gLower).isEqualTo(DeterministicEventId.forGrantChanged("TR-EVPNC-EMSP-01 ", gid, 2, "REVOKED"))
                .isNotEqualTo(DeterministicEventId.forGrantChanged("tr-evpnc-emsp-01", gid, 1, "ACTIVE"));
        assertThat(gLower.version()).isEqualTo(8);
        assertThat(gLower.variant()).isEqualTo(2);
        UUID p1 = DeterministicEventId.forRevocationPropagation("tr-evpnc-emsp-01", tid, 1, "failed_retryable");
        assertThat(p1).isEqualTo(DeterministicEventId.forRevocationPropagation(
                "tr-evpnc-emsp-01", tid, 1, "FAILED_RETRYABLE")).isNotEqualTo(
                DeterministicEventId.forRevocationPropagation("TR-EVPNC-EMSP-01", tid, 2, "FAILED_RETRYABLE"));
        assertThat(p1.version()).isEqualTo(8);
    }

    @Test
    void rejectsInvalidInputsForDeterministicIds() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> DeterministicEventId.forGrantChanged(" ", id, 1, "ACTIVE"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.forGrantChanged("t1", id, 0, "ACTIVE"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.forRevocationPropagation("t1", id, -1, "PENDING"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeterministicEventId.fromCanonical(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

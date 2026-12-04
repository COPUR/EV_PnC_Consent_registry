package com.evpnc.consent.registry.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class JdbcJsonCodecTest {

    private final JdbcJsonCodec codec = new JdbcJsonCodec(new ObjectMapper());

    @Test
    void serializesAndDeserializesStringSetsDeterministically() {
        String json = codec.writeStringSet(List.of("CONTRACT_ID", "OCPI_TOKEN_UID"));
        assertThat(json).isEqualTo("[\"CONTRACT_ID\",\"OCPI_TOKEN_UID\"]");
        assertThat(codec.readStringSet(json)).containsExactlyInAnyOrder("CONTRACT_ID", "OCPI_TOKEN_UID");

        assertThat(codec.writeStringSet(null)).isEqualTo("[]");
        assertThat(codec.readStringSet(null)).isEmpty();
        assertThat(codec.readStringSet("   ")).isEmpty();
    }

    @Test
    void serializesAndDeserializesUuidCollectionsIncludingNullAndBlank() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String json = codec.writeUuidCollection(List.of(first, second));

        assertThat(codec.readUuidList(json)).containsExactly(first, second);
        assertThat(codec.readUuidSet(json)).isEqualTo(Set.of(first, second));

        assertThat(codec.writeUuidCollection(null)).isEqualTo("[]");
        assertThat(codec.readUuidList(null)).isEmpty();
        assertThat(codec.readUuidList(" ")).isEmpty();
        assertThat(codec.readUuidSet(null)).isEmpty();
    }
}

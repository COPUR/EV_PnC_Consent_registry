package com.evpnc.consent.registry.persistence;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Serializes small collection columns to deterministic JSON text for PostgreSQL/H2 compatibility.
 */
@Component
public class JdbcJsonCodec {

    private final ObjectMapper objectMapper;

    public JdbcJsonCodec(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public String writeStringSet(Collection<String> values) {
        Set<String> sorted = values == null ? Set.of() : new TreeSet<>(values);
        return objectMapper.writeValueAsString(sorted);
    }

    public Set<String> readStringSet(String json) {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        String[] array = objectMapper.readValue(json, String[].class);
        return Set.of(array);
    }

    public String writeUuidCollection(Collection<UUID> values) {
        List<String> raw = values == null
                ? List.of()
                : values.stream().map(UUID::toString).toList();
        return objectMapper.writeValueAsString(raw);
    }

    public List<UUID> readUuidList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        String[] array = objectMapper.readValue(json, String[].class);
        return Arrays.stream(array).map(UUID::fromString).toList();
    }

    public Set<UUID> readUuidSet(String json) {
        return Set.copyOf(readUuidList(json));
    }
}

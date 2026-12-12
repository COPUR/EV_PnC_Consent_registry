package com.evpnc.consent.registry.guest;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class GuestAfirOpenApiContractTest {

    private static final Pattern STRICT_TRACEPARENT = Pattern.compile("\\^00-\\(\\?!0\\{32\\}\\)");

    @Test
    @SuppressWarnings("unchecked")
    void guestAfirOpenApi31AndManifestParityAreValid() throws Exception {
        String rawSpec = Files.readString(Path.of("openapi/ev-guest-afir-v1.yaml"));
        assertThat(rawSpec)
                .doesNotContain("nullable: true")
                .contains("https://json-schema.org/draft/2020-12/schema")
                .contains("AFIR_AD_HOC_STATUTORY");
        assertThat(STRICT_TRACEPARENT.matcher(rawSpec).find()).isTrue();

        Map<String, Object> openApi = new Yaml().load(rawSpec);
        assertThat(openApi.get("openapi")).isEqualTo("3.1.0");
        Map<String, Object> paths = (Map<String, Object>) openApi.get("paths");
        assertThat(paths.keySet()).containsAll(List.of(
                "/v1/guest/evses/{evseUid}/channel",
                "/v1/guest/quotes",
                "/v1/guest/preauthorizations",
                "/v1/guest/preauthorizations/{preauthId}/capture"));

        Map<String, Object> components = (Map<String, Object>) openApi.get("components");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        for (Map.Entry<String, Object> entry : schemas.entrySet()) {
            Map<String, Object> schema = (Map<String, Object>) entry.getValue();
            if ("object".equals(schema.get("type"))) {
                assertThat(schema.get("additionalProperties"))
                        .as("Schema %s must set additionalProperties: false", entry.getKey())
                        .isEqualTo(false);
            }
        }

        String manifestRaw = Files.readString(Path.of("api-manifest.yaml"));
        assertThat(manifestRaw)
                .contains("CON-36")
                .contains("openapi/ev-guest-afir-v1.yaml");
    }
}

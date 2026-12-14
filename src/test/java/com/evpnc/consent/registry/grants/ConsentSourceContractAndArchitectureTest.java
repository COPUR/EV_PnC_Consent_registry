package com.evpnc.consent.registry.grants;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class ConsentSourceContractAndArchitectureTest {

    private static final Pattern STRICT_TRACEPARENT = Pattern.compile("\\^00-\\(\\?!0\\{32\\}\\)");

    @Test
    @SuppressWarnings("unchecked")
    void consentSourceOpenApi31AndManifestParityAreValid() throws Exception {
        Path specPath = Path.of("openapi/ev-consent-source-v1.yaml");
        assertThat(Files.exists(specPath)).as("openapi/ev-consent-source-v1.yaml must exist").isTrue();

        String rawSpec = Files.readString(specPath);
        assertThat(rawSpec)
                .doesNotContain("nullable: true")
                .contains("https://json-schema.org/draft/2020-12/schema")
                .contains("EDEVLET_BRIDGE")
                .contains("MOBILE_APP");
        assertThat(STRICT_TRACEPARENT.matcher(rawSpec).find()).isTrue();

        Map<String, Object> openApi = new Yaml().load(rawSpec);
        assertThat(openApi.get("openapi")).isEqualTo("3.1.0");
        Map<String, Object> paths = (Map<String, Object>) openApi.get("paths");
        assertThat(paths.keySet()).containsAll(List.of(
                "/v1/consent-sources/events",
                "/v1/consent-sources/status"));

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

        String lower = rawSpec.toLowerCase();
        assertThat(lower)
                .doesNotContain("tckn")
                .doesNotContain("licenseplate")
                .doesNotContain("email:")
                .doesNotContain("phone:");

        String manifestRaw = Files.readString(Path.of("api-manifest.yaml"));
        assertThat(manifestRaw)
                .contains("CON-15")
                .contains("openapi/ev-consent-source-v1.yaml");
    }

    @Test
    void registryDoesNotImportOrDependOnMcsContractsPerAdr0007PackagingRule() throws Exception {
        List<Path> files = new java.util.ArrayList<>();
        files.add(Path.of("build.gradle"));
        try (Stream<Path> walk = Files.walk(Path.of("src/main"))) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java") || p.toString().endsWith(".properties"))
                    .forEach(files::add);
        }
        for (Path file : files) {
            String content = Files.readString(file);
            assertThat(content)
                    .as("ADR-0007 ACL forbids mcs-contracts leakage in %s", file)
                    .doesNotContain("mcs-contracts");
            if (file.toString().contains("/grants/") || file.toString().contains("/propagation/")) {
                assertThat(content)
                        .as("Hot-path package must not perform filesystem scans in %s", file)
                        .doesNotContain("Files.walk")
                        .doesNotContain("Files.list")
                        .doesNotContain("DirectoryStream")
                        .doesNotContain("listFiles");
            }
        }
    }
}

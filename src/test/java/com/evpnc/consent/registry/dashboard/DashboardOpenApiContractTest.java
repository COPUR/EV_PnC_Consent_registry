package com.evpnc.consent.registry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.evpnc.consent.registry.dashboard.web.DashboardController;
import com.evpnc.consent.registry.dashboard.web.DriverWalletCapsController;
import com.evpnc.consent.registry.dashboard.web.MetricsController;
import com.evpnc.consent.registry.dashboard.web.TelemetryFreshnessController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class DashboardOpenApiContractTest {

    private static final Pattern CLIENT_REQUEST_PATTERN = Pattern.compile("requestJson<\"([^\"]+)\"");
    private static final Pattern STRICT_TRACEPARENT_SCHEMA_PATTERN = Pattern.compile("\\^00-\\(\\?!0\\{32\\}\\)");

    @Test
    @SuppressWarnings("unchecked")
    void openApiManifestArchitectureAndMigrationMatchStrictStandards() throws Exception {
        for (Class<?> controller : List.of(
                MetricsController.class,
                DashboardController.class,
                TelemetryFreshnessController.class,
                DriverWalletCapsController.class)) {
            boolean returnsMap = Arrays.stream(controller.getDeclaredMethods())
                    .anyMatch(m -> m.getGenericReturnType().getTypeName().contains("java.util.Map"));
            assertThat(returnsMap)
                    .as("Controller %s must not return Map", controller.getSimpleName())
                    .isFalse();
        }

        // Hexagonal DAG check: application layer must never import dashboard.web or dashboard.infrastructure
        Path appDir = Path.of("src/main/java/com/evpnc/consent/registry/dashboard/application");
        try (Stream<Path> files = Files.list(appDir)) {
            for (Path javaFile : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(javaFile);
                assertThat(src)
                        .as("Application file %s must not depend on web/infrastructure", javaFile.getFileName())
                        .doesNotContain(".dashboard.web.")
                        .doesNotContain(".dashboard.infrastructure.");
            }
        }

        String v5Migration = Files.readString(Path.of(
                "src/main/resources/db/tenant-migration/V5__create_wallet_caps_tables.sql"));
        assertThat(v5Migration)
                .contains("driver_wallet_caps")
                .contains("wallet_cap_idempotency")
                .contains("'wallet_caps'");

        String openApiRaw = Files.readString(Path.of("openapi/ev-dashboard-v1.yaml"));
        assertThat(openApiRaw)
                .contains("openapi: 3.1.0")
                .contains("jsonSchemaDialect: https://json-schema.org/draft/2020-12/schema")
                .contains("RequiredIdempotencyKeyHeader")
                .contains("TestHealthSummary")
                .contains("escalatedCount")
                .doesNotContain("nullable: true");
        assertThat(STRICT_TRACEPARENT_SCHEMA_PATTERN.matcher(openApiRaw).find())
                .as("TraceparentHeader schema must reject all-zero trace/parent IDs")
                .isTrue();

        Map<String, Object> openApi = new Yaml().load(openApiRaw);
        Map<String, Object> paths = (Map<String, Object>) openApi.get("paths");
        assertThat(paths.keySet()).contains(
                "/actuator/health",
                "/api/v1/metrics",
                "/api/v1/dashboard/summary",
                "/api/v1/telemetry/chargers/freshness",
                "/api/v1/driver/wallet-caps/{walletId}",
                "/api/v1/grants",
                "/api/v1/grants/{grantId}/receipt",
                "/api/v1/grants/{grantId}/revoke",
                "/api/v1/propagation/tasks",
                "/api/v1/propagation/dispatch");

        Map<String, Object> components = (Map<String, Object>) openApi.get("components");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        for (Map.Entry<String, Object> entry : schemas.entrySet()) {
            Map<String, Object> schema = (Map<String, Object>) entry.getValue();
            if ("object".equals(schema.get("type"))) {
                assertThat(schema.get("additionalProperties"))
                        .as("Schema %s must set additionalProperties: false", entry.getKey())
                        .isEqualTo(Boolean.FALSE);
            }
        }

        Map<String, Object> decisionSchema = (Map<String, Object>) schemas.get("DecisionResultResponse");
        Map<String, Object> decisionProps = (Map<String, Object>) decisionSchema.get("properties");
        assertThat(decisionProps.keySet()).contains(
                "tenantId", "driverRef", "hubId", "purposeCode", "correlationId");

        Map<String, Object> taskSchema = (Map<String, Object>) schemas.get("PropagationTaskResponse");
        Map<String, Object> taskProps = (Map<String, Object>) taskSchema.get("properties");
        assertThat(taskProps.keySet()).contains(
                "escalated", "escalatedAt", "escalationReason", "nextAttemptAt");

        String headersFilterSource = Files.readString(Path.of(
                "src/main/java/com/evpnc/consent/registry/dashboard/"
                        + "infrastructure/DashboardSecurityHeadersFilter.java"));
        assertThat(headersFilterSource)
                .contains("STRICT_CSP")
                .contains("default-src 'none'")
                .contains("X-Frame-Options")
                .contains("Referrer-Policy");

        String manifestRaw = Files.readString(Path.of("api-manifest.yaml"));
        assertThat(manifestRaw)
                .contains("registeredExternally: false")
                .contains("autoPush: false")
                .contains("CON-41")
                .contains("EV-KPI-01")
                .contains("EV-KPI-05")
                .contains("openapi/ev-dashboard-v1.yaml")
                .contains("zeroMapResponsesInControllers: true");

        String readme = Files.readString(Path.of("README.md"));
        for (String section : List.of(
                "Business Architecture",
                "Data Architecture",
                "Application Architecture",
                "Technology Architecture",
                "Point of View")) {
            assertThat(readme).contains(section);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void typedUiClientMatchesOpenApi31AndMeetsDomSecurityAndResponsiveA11y() throws Exception {
        Map<String, Object> openApi = new Yaml().load(Files.readString(Path.of("openapi/ev-dashboard-v1.yaml")));
        Set<String> declaredPaths = ((Map<String, Object>) openApi.get("paths")).keySet();

        String generatedDts = Files.readString(Path.of("ui/src/generated/openapi.d.ts"));
        for (String declared : declaredPaths) {
            assertThat(generatedDts)
                    .as("Generated openapi.d.ts must declare %s", declared)
                    .contains("\"" + declared + "\"");
        }

        String clientTs = Files.readString(Path.of("ui/src/client.ts"));
        Matcher matcher = CLIENT_REQUEST_PATTERN.matcher(clientTs);
        Set<String> clientEndpoints = new LinkedHashSet<>();
        while (matcher.find()) {
            clientEndpoints.add(matcher.group(1));
        }
        assertThat(clientEndpoints).isNotEmpty();
        assertThat(declaredPaths).containsAll(clientEndpoints);
        assertThat(clientTs)
                .doesNotContain("X-Principal-Role")
                .doesNotContain("X-Principal-Id")
                .contains("bytes.every((b) => b === 0)");

        int requireAuthFalseCount = clientTs.split("requireAuth: false", -1).length - 1;
        assertThat(requireAuthFalseCount)
                .as("Only public /actuator/health may use requireAuth: false")
                .isEqualTo(1);

        String appTs = Files.readString(Path.of("ui/src/app.ts"));
        String indexHtml = Files.readString(Path.of("ui/src/index.html"));
        String staticClientJs = Files.readString(Path.of("src/main/resources/static/client.js"));
        String staticAppJs = Files.readString(Path.of("src/main/resources/static/app.js"));
        String staticIndexHtml = Files.readString(Path.of("src/main/resources/static/index.html"));
        String staticTokensCss = Files.readString(Path.of("src/main/resources/static/tokens.css"));

        for (String uiAsset : List.of(appTs, staticAppJs, indexHtml, staticIndexHtml)) {
            assertThat(uiAsset)
                    .doesNotContain(".innerHTML")
                    .doesNotContain(".outerHTML")
                    .doesNotContain("insertAdjacentHTML")
                    .doesNotContain("document.write")
                    .doesNotContain("escapeText(");
        }

        assertThat(appTs).doesNotContain("fetch(");
        assertThat(indexHtml)
                .doesNotContain("style=\"")
                .contains("id=\"grants-table-wrap\" tabindex=\"0\" role=\"region\"")
                .contains("id=\"sessions-table-wrap\" tabindex=\"0\" role=\"region\"")
                .contains("id=\"chargers-table-wrap\" tabindex=\"0\" role=\"region\"");
        assertThat(staticIndexHtml)
                .doesNotContain("style=\"")
                .contains("id=\"grants-table-wrap\" tabindex=\"0\" role=\"region\"")
                .contains("id=\"sessions-table-wrap\" tabindex=\"0\" role=\"region\"")
                .contains("id=\"chargers-table-wrap\" tabindex=\"0\" role=\"region\"")
                .contains("/tokens.css")
                .contains("/client.js")
                .contains("/app.js")
                .contains("/favicon.svg");

        assertThat(staticClientJs)
                .contains("EvPncDashboardClient")
                .doesNotContain("X-Principal-Role")
                .doesNotContain("localStorage")
                .doesNotContain("sessionStorage");
        assertThat(staticAppJs)
                .doesNotContain("localStorage")
                .doesNotContain("sessionStorage");
        assertThat(staticTokensCss).contains("--touch-min: 44px").contains("[data-theme=\"dark\"]");
    }
}

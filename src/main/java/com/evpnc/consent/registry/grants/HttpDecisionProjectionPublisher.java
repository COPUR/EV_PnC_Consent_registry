package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.safeguards.SafeguardRecord;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
// Spring Boot 4.1.2 ships Jackson 3 under tools.jackson.databind (verified by ./gradlew check)
import tools.jackson.databind.ObjectMapper;

/**
 * HTTP adapter pushing safeguard and grant projections to Decision's {@code /v1/projections/**} endpoints.
 */
@Component
public class HttpDecisionProjectionPublisher implements DecisionProjectionPublisher {

    private static final Logger log = LoggerFactory.getLogger(HttpDecisionProjectionPublisher.class);
    private final ObjectMapper objectMapper;
    private final String decisionServiceUrl;
    private final boolean failOnError;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public HttpDecisionProjectionPublisher(
            ObjectMapper objectMapper,
            @Value("${registry.decision.service-url:}") String decisionServiceUrl,
            @Value("${registry.decision.fail-on-error:true}") boolean failOnError) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        String trimmed = decisionServiceUrl == null ? "" : decisionServiceUrl.trim();
        this.decisionServiceUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        this.failOnError = failOnError;
    }

    @Override
    public void publishGrantActive(ConsentGrant grant, SafeguardRecord safeguard) {
        if (decisionServiceUrl.isBlank()) {
            return;
        }
        String tenantId = grant.tenantId().value();
        Map<String, Object> sg = new LinkedHashMap<>();
        sg.put("safeguardId", safeguard.safeguardId());
        sg.put("tenantId", tenantId);
        sg.put("version", 1L);
        sg.put("hubId", safeguard.hubId());
        sg.put("destinationCountry", safeguard.jurisdictionCountry());
        sg.put("mechanism", safeguard.mechanism().name());
        sg.put("status", safeguard.status().name());
        sg.put("boardNotificationRef", safeguard.contractReference());
        sg.put("effectiveFrom", safeguard.effectiveFrom());
        sg.put("expiresAt", safeguard.expiresAt());
        sg.put("updatedAt", safeguard.updatedAt());
        postJson("/v1/projections/safeguards", tenantId, sg);
        postJson("/v1/projections/grants", tenantId, toGrantPayload(grant, "ACTIVE"));
    }

    @Override
    public void publishGrantRevoked(ConsentGrant grant) {
        if (decisionServiceUrl.isBlank()) {
            return;
        }
        postJson("/v1/projections/grants", grant.tenantId().value(), toGrantPayload(grant, "REVOKED"));
    }

    private void postJson(String path, String tenantId, Map<String, Object> payload) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(decisionServiceUrl + path))
                .timeout(Duration.ofSeconds(5))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(TenantRequestResolver.HEADER_TENANT_ID, tenantId)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest httpReq = attrs.getRequest();
            String auth = httpReq.getHeader(HttpHeaders.AUTHORIZATION);
            if (auth != null && !auth.isBlank()) {
                req.header(HttpHeaders.AUTHORIZATION, auth.trim());
            }
            String correlationId = httpReq.getHeader(TenantRequestResolver.HEADER_CORRELATION_ID);
            if (correlationId != null && !correlationId.isBlank()) {
                req.header(TenantRequestResolver.HEADER_CORRELATION_ID, correlationId.trim());
            }
            String traceparent = httpReq.getHeader("traceparent");
            if (traceparent != null && !traceparent.isBlank()) {
                req.header("traceparent", traceparent.trim());
            }
        }
        try {
            HttpResponse<String> res = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                handleFailure("Decision projection " + path + " returned HTTP " + res.statusCode(), null);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            handleFailure("Interrupted publishing projection to " + path, ex);
        } catch (IOException | IllegalArgumentException ex) {
            handleFailure("Failed publishing projection to " + path + ": " + ex.getMessage(), ex);
        }
    }

    private void handleFailure(String message, Exception cause) {
        if (failOnError) {
            throw new DomainException(ErrorKind.INTERNAL, "DECISION_PROJECTION_FAILED", message);
        }
        log.warn(message, cause);
    }

    private static Map<String, Object> toGrantPayload(ConsentGrant grant, String status) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("grantId", grant.grantId());
        map.put("tenantId", grant.tenantId().value());
        map.put("version", grant.version());
        map.put("driverRef", grant.driverRef());
        map.put("hubId", grant.hubId());
        map.put("purposes", Set.of(grant.purposeCode()));
        map.put("dataCategories", grant.dataCategories());
        map.put("status", status);
        map.put("safeguardId", grant.safeguardId());
        map.put("grantedAt", grant.grantedAt());
        map.put("expiresAt", grant.expiresAt());
        Instant revokedAt = grant.revokedAt();
        if ("REVOKED".equalsIgnoreCase(status) && revokedAt == null) {
            revokedAt = grant.updatedAt();
        }
        map.put("revokedAt", revokedAt);
        map.put("updatedAt", grant.updatedAt());
        return map;
    }
}

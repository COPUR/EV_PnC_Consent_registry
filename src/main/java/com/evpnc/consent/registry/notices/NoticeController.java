package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant-isolated REST API for reading and publishing versioned consent notices (RC-CAT-003).
 */
@RestController
@RequestMapping("/api/v1/notices")
public class NoticeController {

    private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final NoticeService noticeService;
    private final TenantRequestResolver tenantRequestResolver;

    public NoticeController(
            NoticeService noticeService,
            TenantRequestResolver tenantRequestResolver) {
        this.noticeService = Objects.requireNonNull(noticeService, "noticeService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @GetMapping
    public ResponseEntity<List<NoticeResponse>> listNotices(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String purposeCode,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) NoticeStatus status) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        List<NoticeResponse> notices = noticeService
                .listNotices(scope.tenantId(), scope.principal(), purposeCode, language, status)
                .stream()
                .map(NoticeResponse::from)
                .toList();
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(notices);
    }

    @GetMapping("/{noticeId}")
    public ResponseEntity<NoticeResponse> getNotice(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID noticeId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        ConsentNotice notice = noticeService.getNotice(scope.tenantId(), scope.principal(), noticeId);
        return ResponseEntity.ok()
                .eTag("\"" + notice.noticeVersion() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(NoticeResponse.from(notice));
    }

    @PostMapping
    public ResponseEntity<NoticeResponse> publishNotice(
            @RequestHeader HttpHeaders headers,
            @RequestBody PublishNoticeRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        NoticeService.PublishNoticeResult result = noticeService.publishNotice(
                new NoticeService.PublishNoticeCommand(
                        scope.tenantId(),
                        scope.principal(),
                        request.purposeCode(),
                        request.noticeVersion(),
                        request.language(),
                        request.title(),
                        request.content(),
                        request.contentHash(),
                        idempotencyKey,
                        request.materialChange()));
        ConsentNotice notice = result.notice();
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/api/v1/notices/" + notice.noticeId()))
                .eTag("\"" + notice.noticeVersion() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(NoticeResponse.from(notice));
    }

    public record PublishNoticeRequest(
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content,
            String contentHash,
            Boolean materialChange) {
    }

    public record NoticeResponse(
            UUID noticeId,
            String tenantId,
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content,
            String contentHash,
            boolean materialChange,
            NoticeStatus status,
            String publishedBy,
            Instant publishedAt,
            Instant updatedAt) {

        static NoticeResponse from(ConsentNotice notice) {
            return new NoticeResponse(
                    notice.noticeId(),
                    notice.tenantId().value(),
                    notice.purposeCode(),
                    notice.noticeVersion(),
                    notice.language(),
                    notice.title(),
                    notice.content(),
                    notice.contentHash(),
                    notice.materialChange(),
                    notice.status(),
                    notice.publishedBy(),
                    notice.publishedAt(),
                    notice.updatedAt());
        }
    }
}

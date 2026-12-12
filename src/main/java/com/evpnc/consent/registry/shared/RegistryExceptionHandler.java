package com.evpnc.consent.registry.shared;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Translates domain and transport exceptions into consistent RFC 9457 problem payloads.
 */
@RestControllerAdvice
public class RegistryExceptionHandler {

    private static final String ERROR_TYPE_PREFIX = "https://errors.evpnc.example/";
    private static final String HEADER_CORRELATION_ID = "X-Correlation-Id";

    private final Clock clock;

    public RegistryExceptionHandler(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ApiProblemResponse> handleDomainException(
            DomainException ex,
            HttpServletRequest request) {
        HttpStatus status = mapStatus(ex.getErrorKind());
        return buildResponse(status, ex.getErrorCode(), ex.getMessage(), request, List.of());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiProblemResponse> handleUnreadableBody(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "INVALID_REQUEST_BODY",
                "Malformed or unreadable JSON request payload",
                request,
                List.of());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiProblemResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "INVALID_PARAMETER",
                "Invalid value for parameter '" + ex.getName() + "'",
                request,
                List.of());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiProblemResponse> handleMissingHeader(
            MissingRequestHeaderException ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "MISSING_HEADER",
                "Missing required header: " + ex.getHeaderName(),
                request,
                List.of());
    }

    @ExceptionHandler(ServletRequestBindingException.class)
    public ResponseEntity<ApiProblemResponse> handleBindingError(
            ServletRequestBindingException ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "REQUEST_BINDING_ERROR",
                ex.getMessage() != null ? ex.getMessage() : "Invalid request binding",
                request,
                List.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiProblemResponse> handleValidationError(
            MethodArgumentNotValidException ex,
            HttpServletRequest request) {
        List<ApiProblemResponse.FieldValidationDetail> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> new ApiProblemResponse.FieldValidationDetail(
                        err.getField(),
                        "VALIDATION_ERROR",
                        err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value"))
                .toList();
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED",
                "Request validation failed",
                request,
                fieldErrors);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiProblemResponse> handleIllegalArgument(
            IllegalArgumentException ex,
            HttpServletRequest request) {
        String detail = ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : "Invalid request argument";
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", detail, request, List.of());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiProblemResponse> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.METHOD_NOT_ALLOWED,
                "METHOD_NOT_ALLOWED",
                "HTTP method not supported: " + ex.getMethod(),
                request,
                List.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiProblemResponse> handleUnexpected(
            Exception ex,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "Unexpected internal error",
                request,
                List.of());
    }

    private ResponseEntity<ApiProblemResponse> buildResponse(
            HttpStatus status,
            String code,
            String detail,
            HttpServletRequest request,
            List<ApiProblemResponse.FieldValidationDetail> errors) {
        String normalizedSlug = code.toLowerCase(Locale.ROOT).replace('_', '-');
        String rawCorrelation = request.getHeader(HEADER_CORRELATION_ID);
        String correlationId = (rawCorrelation != null && !rawCorrelation.isBlank())
                ? rawCorrelation.trim()
                : null;
        ApiProblemResponse body = new ApiProblemResponse(
                ERROR_TYPE_PREFIX + normalizedSlug,
                status.getReasonPhrase(),
                status.value(),
                code,
                detail,
                request.getRequestURI(),
                correlationId,
                clock.instant(),
                errors);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static HttpStatus mapStatus(ErrorKind errorKind) {
        switch (errorKind) {
            case BAD_REQUEST:
                return HttpStatus.BAD_REQUEST;
            case UNAUTHORIZED:
                return HttpStatus.UNAUTHORIZED;
            case FORBIDDEN:
                return HttpStatus.FORBIDDEN;
            case PAYMENT_REQUIRED:
                return HttpStatus.PAYMENT_REQUIRED;
            case NOT_FOUND:
                return HttpStatus.NOT_FOUND;
            case CONFLICT:
                return HttpStatus.CONFLICT;
            case INTERNAL:
                return HttpStatus.INTERNAL_SERVER_ERROR;
            default:
                return HttpStatus.INTERNAL_SERVER_ERROR;
        }
    }
}

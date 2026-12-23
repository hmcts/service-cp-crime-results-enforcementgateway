package uk.gov.hmcts.cp.controller;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import uk.gov.hmcts.cp.client.LibraCallException;
import uk.gov.hmcts.cp.openapi.model.ErrorResponse;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Error mapping for the gateway contract. A payload that fails validation returns 400. A failed Libra/APIM call returns
 * one status per failure kind (workflow feature 008, CIMD-4635, contracts/gateway-failure-responses.md): 503
 * {@code LIBRA_NOT_DELIVERED} (safe to retry), 422 {@code LIBRA_REJECTED}, 504 {@code LIBRA_OUTCOME_UNKNOWN}, 502
 * {@code LIBRA_INVALID_RESPONSE}; Libra's status and error fields stay in {@code details}. While enforcement is off (workflow feature 008, FR-028) both endpoints answer 503
 * {@code ENFORCEMENT_DISABLED}. Messages never echo the request payload (PII, FR-017).
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
        HttpMessageNotReadableException.class})
    public ResponseEntity<ErrorResponse> handleInvalidPayload(final Exception e) {
        log.warn("Rejected hearing-result payload: {}", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(error("INVALID_PAYLOAD", "Request does not match the HearingResultedRequest contract", Map.of()));
    }

    @ExceptionHandler(LibraCallException.class)
    public ResponseEntity<ErrorResponse> handleLibraCallFailure(final LibraCallException e) {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("libraStatus", e.getLibraStatus());
        details.put("errorCode", e.getErrorCode());
        details.put("errorDescription", e.getErrorDescription());
        final HttpStatus status = switch (e.getKind()) {
            case NOT_DELIVERED -> HttpStatus.SERVICE_UNAVAILABLE;
            case REJECTED -> HttpStatus.UNPROCESSABLE_CONTENT;
            case OUTCOME_UNKNOWN -> HttpStatus.GATEWAY_TIMEOUT;
            case INVALID_RESPONSE -> HttpStatus.BAD_GATEWAY;
        };
        return ResponseEntity.status(status).body(error("LIBRA_" + e.getKind().name(), e.getMessage(), details));
    }

    /** Workflow feature 008 (FR-028): enforcement is switched off here; nothing was sent to Libra. */
    @ExceptionHandler(EnforcementDisabledException.class)
    public ResponseEntity<ErrorResponse> handleEnforcementDisabled(final EnforcementDisabledException e) {
        log.warn("Enforcement request not forwarded: enforcement is off (503)");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(error("ENFORCEMENT_DISABLED", e.getMessage(), Map.of()));
    }

    private static ErrorResponse error(final String code, final String message, final Map<String, Object> details) {
        final ErrorResponse response = new ErrorResponse();
        response.setError(code);
        response.setMessage(message);
        response.setDetails(details);
        response.setTimestamp(Instant.now());
        response.setTraceId(MDC.get("traceId"));
        return response;
    }
}

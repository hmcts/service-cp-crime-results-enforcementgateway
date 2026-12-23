package uk.gov.hmcts.cp.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import uk.gov.hmcts.cp.client.LibraCallException;
import uk.gov.hmcts.cp.openapi.model.ErrorResponse;

import java.io.IOException;
import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Workflow feature 008 (CIMD-4635, research R2, contracts/gateway-failure-responses.md; tasks T020): one status and error
 * code per failure kind, Libra's status and error fields kept in {@code details}.
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void notDeliveredShouldBe503() {
        final ResponseEntity<ErrorResponse> response = handler.handleLibraCallFailure(
                LibraCallException.noResponse(new IOException(new ConnectException("Connection refused"))));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().getError()).isEqualTo("LIBRA_NOT_DELIVERED");
        assertThat(response.getBody().getDetails()).containsEntry("libraStatus", null);
    }

    @Test
    void libra5xxShouldBe503WithItsStatus() {
        final ResponseEntity<ErrorResponse> response = handler.handleLibraCallFailure(LibraCallException.fromResponse(503, null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().getDetails()).containsEntry("libraStatus", 503);
    }

    @Test
    void rejectedShouldBe422WithLibrasErrorFields() {
        final ResponseEntity<ErrorResponse> response = handler.handleLibraCallFailure(LibraCallException.fromResponse(422,
                "{\"errorCode\":\"E422\",\"errorDescription\":\"Account closed\"}"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(response.getBody().getError()).isEqualTo("LIBRA_REJECTED");
        assertThat(response.getBody().getDetails()).containsEntry("libraStatus", 422).containsEntry("errorCode", "E422")
                .containsEntry("errorDescription", "Account closed");
    }

    @Test
    void outcomeUnknownShouldBe504() {
        final ResponseEntity<ErrorResponse> response = handler.handleLibraCallFailure(
                LibraCallException.noResponse(new IOException("timed out")));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(response.getBody().getError()).isEqualTo("LIBRA_OUTCOME_UNKNOWN");
    }

    @Test
    void invalidResponseShouldBe502WithTheAcceptedStatus() {
        final ResponseEntity<ErrorResponse> response = handler.handleLibraCallFailure(
                LibraCallException.invalidResponse(200, "empty response body"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().getError()).isEqualTo("LIBRA_INVALID_RESPONSE");
        assertThat(response.getBody().getDetails()).containsEntry("libraStatus", 200).containsEntry("errorCode", "INVALID_RESPONSE");
    }

    @Test
    void invalidPayloadShouldStay400() {
        final ResponseEntity<ErrorResponse> response = handler.handleInvalidPayload(new IllegalArgumentException("x"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getError()).isEqualTo("INVALID_PAYLOAD");
    }
}

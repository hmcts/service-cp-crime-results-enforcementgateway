package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.json.JsonCompareMode;
import uk.gov.hmcts.cp.config.RestClientConfig;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import uk.gov.hmcts.cp.openapi.model.HearingResultedResponse;
import uk.gov.hmcts.cp.support.HearingResultedFixtures;

import java.io.IOException;
import java.net.ServerSocket;
import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.hamcrest.Matchers.not;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(OutputCaptureExtension.class)
class LibraClientResultHearingTest {

    /** Request PII and response bank details in the fixtures, which must never be logged (FR-017). */
    private static final String[] NEVER_LOGGED = {"Edward", "Harrison", "2002-01-10", "NH195839C", "1 High Street", "N17 6RT",
        "10246456", "148941"};

    private static final String BASE_URL = "http://libra.test";
    private static final String APIM_SUBSCRIPTION_KEY = "test-subscription-key";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @Test
    void shouldPostToApimAndReturnTheResponseBody() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(header("Ocp-Apim-Subscription-Key", APIM_SUBSCRIPTION_KEY))
                .andExpect(content().json(HearingResultedFixtures.requestJson()))
                // absent optional blocks must not be sent as JSON nulls (Libra schemas: additionalProperties false, not nullable)
                .andExpect(content().string(not(containsString("null"))))
                .andRespond(withSuccess(HearingResultedFixtures.responseJson(), MediaType.APPLICATION_JSON));

        final HearingResultedResponse response = client().resultHearing(HearingResultedFixtures.request());

        assertThat(response.getCaseUrn()).isEqualTo("E012345678");
        assertThat(response.getCorrelationId()).isEqualTo("9f3d2e42-8d30-4d16-9dd6-6d4e26889d5c");
        assertThat(response.getNowsDataItems().getAccountBalance()).isEqualByComparingTo(new BigDecimal("125.5"));
        server.verify();
    }

    @Test
    void shouldThrowLibraCallExceptionWithLibraErrorFields() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withStatus(NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errorCode\":\"E404\",\"errorDescription\":\"No GoB enforcement record\"}"));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(404);
                    assertThat(e.getErrorCode()).isEqualTo("E404");
                    assertThat(e.getErrorDescription()).isEqualTo("No GoB enforcement record");
                });
    }

    @Test
    void shouldKeepStatusWhenErrorBodyIsNotLibraJson() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(INTERNAL_SERVER_ERROR).body("upstream down"));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(500);
                    assertThat(e.getErrorCode()).isNull();
                });
    }

    @Test
    void shouldThrowLibraCallExceptionForBadRequest() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"errorCode\":\"E400\",\"errorDescription\":\"Validation error\"}"));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(400);
                    assertThat(e.getErrorCode()).isEqualTo("E400");
                });
    }

    @Test
    void shouldThrowLibraCallExceptionWithoutStatusOnTransportFailure() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withException(new IOException("connection reset")));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isNull());
    }

    private LibraClient client() {
        return new LibraClient(builder, BASE_URL, APIM_SUBSCRIPTION_KEY);
    }

    @Test
    void acceptedWithEmptyBodyShouldBeInvalidResponseNotACrash() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess());

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(200);
                    assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE);
                });
    }

    @Test
    void acceptedWithNonJsonOrInvalidBodyShouldBeInvalidResponse() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess("<html>ok</html>", MediaType.TEXT_HTML));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE));
    }

    @Test
    void acceptedWithUnknownEnumValueShouldBeInvalidResponse() {
        final String body = HearingResultedFixtures.responseJson().replace("\"accountBalance\": 125.5",
                "\"accountBalance\": 125.5, \"defendant\": {\"parentGuardian\": {\"parentToPayFlag\": \"XX\"}}");
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE));
    }

    // HearingResultedResponse requires caseUrn, timestamp and nowsDataItems; a reply without one must not become a 200
    @ParameterizedTest
    @ValueSource(strings = {"caseUrn", "timestamp", "nowsDataItems"})
    void acceptedWithoutARequiredFieldShouldBeInvalidResponse(final String field) {
        final ObjectNode body = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.responseJson());
        body.remove(field);
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(200);
                    assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE);
                });
    }

    // CIMD-4611 (contract v0.6.0): when no NOWS data is requested, Libra leaves nowsDataItems out of its reply
    @Test
    void acceptedWithoutNowsDataItemsShouldBeReturnedWhenNoneWereRequested() {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.remove("nowsDataRequest");
        final ObjectNode body = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.responseJson());
        body.remove("nowsDataItems");
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));

        final HearingResultedResponse response = client().resultHearing(
                LibraClient.JSON.treeToValue(request, HearingResultedRequest.class));

        assertThat(response.getCaseUrn()).isEqualTo("E012345678");
        assertThat(response.getNowsDataItems()).isNull();
        server.verify();
    }

    @Test
    void redirectShouldBeALibraFailure() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(org.springframework.http.HttpStatus.FOUND));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isEqualTo(302));
    }

    // the INVALID_RESPONSE status is the one Libra sent, not always 200
    @Test
    void accepted201WithEmptyBodyShouldReport201() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(org.springframework.http.HttpStatus.CREATED));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(201);
                    assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE);
                });
    }

    // Welsh text survives a reply without a JSON content type (which would otherwise be read as ISO-8859-1)
    @Test
    void replyShouldBeReadAsUtf8WhateverItsContentType() {
        final String body = HearingResultedFixtures.responseJson().replace("\"accountBalance\": 125.5",
                "\"accountBalance\": 125.5, \"accountNumber\": \"Llŷr-Ŵ\"");
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withSuccess(body.getBytes(java.nio.charset.StandardCharsets.UTF_8), MediaType.TEXT_PLAIN));

        assertThat(client().resultHearing(HearingResultedFixtures.request()).getNowsDataItems().getAccountNumber()).isEqualTo("Llŷr-Ŵ");
    }

    // only the caseUrn and the outcome are logged, never the request or reply
    @Test
    void acceptedCallShouldLogTheCaseUrnOnly(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withSuccess(HearingResultedFixtures.responseJson(), MediaType.APPLICATION_JSON));

        client().resultHearing(HearingResultedFixtures.request());

        assertThat(output.getAll()).contains("Libra hearingResulted (via APIM) accepted for caseUrn E012345678")
                .doesNotContain(NEVER_LOGGED).doesNotContain(APIM_SUBSCRIPTION_KEY);
    }

    // Libra's errorDescription can quote payload values: it goes back to the workflow in the 502, but is never logged
    @Test
    void rejectedCallShouldLogStatusAndErrorCodeButNotTheErrorDescription(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"errorCode\":\"E400\",\"errorDescription\":\"forename Synthname is invalid\"}"));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class,
                        e -> assertThat(e.getErrorDescription()).isEqualTo("forename Synthname is invalid"));
        assertThat(output.getAll()).contains("Libra hearingResulted (via APIM) failed for caseUrn E012345678 with HTTP 400 (E400)")
                .doesNotContain("Synthname").doesNotContain(NEVER_LOGGED);
    }

    // a 2xx reply that isn't a HearingResultedResponse: the parser message can quote reply values, so only its class is logged
    @Test
    void invalidAcceptedReplyShouldNotLogTheReply(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(withSuccess("{\"caseUrn\": \"E012345678\", \"timestamp\": \"Synthsecret-not-a-date\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(200);
                    assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE);
                    assertThat(e.getErrorDescription()).doesNotContain("Synthsecret");
                });
        assertThat(output.getAll()).contains("is not a HearingResultedResponse").doesNotContain("Synthsecret").doesNotContain(NEVER_LOGGED);
    }

    // CIMD-4611: nowsDataItems is required in the reply only when NOWS data was requested
    @Test
    void acceptedWithoutNowsDataItemsShouldBeInvalidWhenSomeWereRequested() {
        final ObjectNode body = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.responseJson());
        body.remove("nowsDataItems");
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));

        assertThat(HearingResultedFixtures.request().getNowsDataRequest().getNowsDataItems()).isNotEmpty();
        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(200);
                    assertThat(e.getErrorCode()).isEqualTo(LibraCallException.INVALID_RESPONSE);
                    assertThat(e.getErrorDescription()).isEqualTo("response body lacks a required HearingResultedResponse field");
                });
    }

    // CIMD-4251: absent optional blocks (paymentTerms, nowsDataRequest) and nulls are left out of what APIM receives
    @Test
    void absentOptionalBlocksShouldNotBeSentAsNulls() {
        final HearingResultedRequest request = HearingResultedFixtures.request();
        request.setPaymentTerms(null);
        request.setNowsDataRequest(null);
        request.setEmployerDetails(null);
        request.getDefendantDetails().setForename(null);
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andExpect(content().string(not(containsString("null"))))
                .andExpect(content().string(not(containsString("paymentTerms"))))
                .andExpect(content().string(not(containsString("nowsDataRequest"))))
                .andExpect(content().string(not(containsString("forename"))))
                .andRespond(withSuccess(HearingResultedFixtures.responseJson().replace("\"nowsDataItems\"", "\"unused\""),
                        MediaType.APPLICATION_JSON));

        assertThat(client().resultHearing(request).getCaseUrn()).isEqualTo("E012345678");
        server.verify();
    }

    // CIMD-4251 (Libra v0.8.0): every payment terms field reaches APIM under its v0.8.0 name and value
    @Test
    void fullPaymentTermsShouldBeSentUnderTheirV080Names() {
        final ObjectNode json = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        final String paymentTerms = "{\"instalmentFrequency\":\"M\",\"paymentDueDate\":\"2031-02-03\",\"instalmentAmount\":31.29,"
                + "\"lumpSum\":2500.37,\"paymentCardRequested\":\"Y\",\"parentToPay\":\"Y\",\"enforcementOverride\":\"TSTOVR\","
                + "\"enforcementOverrideEnforcer\":12,\"enforcementOverrideLjaCode\":3456}";
        json.set("paymentTerms", LibraClient.JSON.readTree(paymentTerms));
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andExpect(jsonPath("$.paymentTerms")
                        .value(aMapWithSize(9)))
                // LENIENT: nowsDataItems is a set, sent in any order; the size check above rules out extra paymentTerms fields
                .andExpect(content().json(json.toString(), JsonCompareMode.LENIENT))
                .andExpect(content().string(not(containsString("\"paymentTerms\":\"")))) // no pre-v0.6.0 field name
                .andRespond(withSuccess(HearingResultedFixtures.responseJson(), MediaType.APPLICATION_JSON));

        client().resultHearing(LibraClient.JSON.treeToValue(json, HearingResultedRequest.class));
        server.verify();
    }

    // a real refused connection (nothing listening), through the production Libra RestClient builder
    @Test
    void connectionRefusedShouldBeNoResponseAndLogTheExceptionClassOnly(final CapturedOutput output)
            throws IOException {
        final int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        final LibraClient client = new LibraClient(new RestClientConfig().libraRestClientBuilder(1000, 1000),
                "http://localhost:" + closedPort, APIM_SUBSCRIPTION_KEY);

        assertThatThrownBy(() -> client.resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isNull();
                    assertThat(e.getErrorCode()).isNull();
                    assertThat(e.getMessage()).isEqualTo("Libra hearing-result call failed (no response)");
                    // feature 008 (CIMD-4635): the connection was never opened, so Libra certainly did not get it
                    assertThat(e.getKind()).isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
                });
        assertThat(output.getAll()).contains("Libra hearingResulted (via APIM) got no response for caseUrn E012345678: ResourceAccessException")
                .doesNotContain("Connection refused").doesNotContain(NEVER_LOGGED)
                .doesNotContain("at uk.gov.hmcts.cp.client.LibraClient.resultHearing");
    }

    // LibraCallException.fromResponse: Libra's error JSON is best effort; anything else keeps the status only
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "[1,2]", "\"text\"", "{\"errorCode\":null}", "{\"other\":\"x\"}", "{broken"})
    void errorBodyWithoutLibraErrorFieldsShouldKeepTheStatusOnly(final String body) {
        final LibraCallException e = LibraCallException.fromResponse(503, body);

        assertThat(e.getLibraStatus()).isEqualTo(503);
        assertThat(e.getErrorCode()).isNull();
        assertThat(e.getErrorDescription()).isNull();
        assertThat(e.getMessage()).isEqualTo("Libra hearing-result call failed with HTTP 503");
    }

    @Test
    void serviceUnavailableShouldCarryLibraErrorFields() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(withStatus(SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body("{\"errorCode\":\"E503\",\"errorDescription\":\"GoB unavailable\"}"));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getLibraStatus()).isEqualTo(503);
                    assertThat(e.getErrorCode()).isEqualTo("E503");
                    assertThat(e.getErrorDescription()).isEqualTo("GoB unavailable");
                });
    }

    // ---- Workflow feature 008 (CIMD-4635, research R2; tasks T019): the failure kind of every failure ----

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503})
    void libraOrApimNotHandlingTheRequestShouldBeNotDelivered(final int status) {
        assertThat(LibraCallException.fromResponse(status, null).getKind()).isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
    }

    // feature 008 review (decision 2026-12-22): APIM's own 504 comes while a slow Libra may still process the request
    @org.junit.jupiter.api.Test
    void apimGatewayTimeoutShouldBeOutcomeUnknown() {
        assertThat(LibraCallException.fromResponse(504, null).getKind()).isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 400, 401, 403, 404, 409, 422})
    void libraOrApimRefusingTheRequestShouldBeRejected(final int status) {
        assertThat(LibraCallException.fromResponse(status, null).getKind()).isEqualTo(LibraCallException.Kind.REJECTED);
    }

    @Test
    void anAcceptedButInvalidReplyShouldBeInvalidResponse() {
        assertThat(LibraCallException.invalidResponse(200, "empty response body").getKind())
                .isEqualTo(LibraCallException.Kind.INVALID_RESPONSE);
    }

    @Test
    void aConnectionNeverOpenedShouldBeNotDelivered() {
        final org.springframework.web.client.ResourceAccessException wrapped =
                new org.springframework.web.client.ResourceAccessException("I/O error", new java.io.IOException(
                        new java.net.ConnectException("Connection refused")));
        assertThat(LibraCallException.noResponse(wrapped).getKind()).isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
        assertThat(LibraCallException.noResponse(new java.net.http.HttpConnectTimeoutException("connect timed out")).getKind())
                .isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
        assertThat(LibraCallException.noResponse(new java.net.UnknownHostException("apim.example")).getKind())
                .isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
        assertThat(LibraCallException.noResponse(new java.io.IOException(new java.nio.channels.UnresolvedAddressException())).getKind())
                .isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
        assertThat(LibraCallException.noResponse(new java.net.NoRouteToHostException("no route")).getKind())
                .isEqualTo(LibraCallException.Kind.NOT_DELIVERED);
    }

    @Test
    void noReplyAfterSendingShouldBeOutcomeUnknown() {
        assertThat(LibraCallException.noResponse(new java.net.http.HttpTimeoutException("request timed out")).getKind())
                .isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN);
        assertThat(LibraCallException.noResponse(new java.io.IOException("Connection reset")).getKind())
                .isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN);
        assertThat(LibraCallException.noResponse(null).getKind()).isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN);
    }

    @Test
    void anIoErrorAfterSendingShouldBeOutcomeUnknown() {
        server.expect(requestTo(BASE_URL + "/hearingResulted"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withException(
                        new java.net.SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class,
                        e -> assertThat(e.getKind()).isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN));
    }

    // workflow feature 008 test review: a client failure that is not a transport error (e.g. a converter fault) happens
    // after the request may have gone: outcome unknown, never resent automatically
    @org.junit.jupiter.api.Test
    void aClientFailureOtherThanTransportShouldBeOutcomeUnknown() {
        server.expect(requestTo(BASE_URL + "/hearingResulted")).andRespond(request -> {
            throw new org.springframework.web.client.RestClientException("converter failure");
        });

        assertThatThrownBy(() -> client().resultHearing(HearingResultedFixtures.request()))
                .isInstanceOfSatisfying(LibraCallException.class, e -> {
                    assertThat(e.getKind()).isEqualTo(LibraCallException.Kind.OUTCOME_UNKNOWN);
                    assertThat(e.getLibraStatus()).isNull();
                });
    }
}

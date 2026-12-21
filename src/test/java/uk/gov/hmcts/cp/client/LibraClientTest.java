package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpStatus.ACCEPTED;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.FOUND;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * {@code confirmHearing} (feature 007, research R7): the same call, JSON, subscription key and log lines as when the
 * gateway's own listener used it, but a failure is now thrown instead of returned as {@code false}, so
 * {@code POST /confirmedHearing} answers 502. Same cases as before: accepted, Libra failure, redirect, error body not
 * logged, transport failure.
 */
@ExtendWith(OutputCaptureExtension.class)
class LibraClientTest {

    private static final String BASE_URL = "http://libra.test";
    private static final String APIM_SUBSCRIPTION_KEY = "test-subscription-key";
    private static final ConfirmedHearing CONFIRMED_HEARING = new ConfirmedHearing().caseUrn("12GD3456789")
            .courtHearingLocation("B01LY").dateOfHearing(LocalDate.parse("2026-07-15")).timeOfHearing("10:00");

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final LibraClient client = new LibraClient(builder, BASE_URL, APIM_SUBSCRIPTION_KEY);

    // QA can see that APIM accepted the callback: the caseUrn only, never the payload (constitution IV)
    @Test
    void shouldPostTheSameJsonWithTheSubscriptionKeyAndLogTheCaseUrnWhenApimAccepts(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/confirmedHearing"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(header("Ocp-Apim-Subscription-Key", APIM_SUBSCRIPTION_KEY))
                .andExpect(content().json("""
                        {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY","dateOfHearing":"2026-07-15","timeOfHearing":"10:00"}""",
                        JsonCompareMode.STRICT))
                .andRespond(withStatus(ACCEPTED));

        assertThatCode(() -> client.confirmHearing(CONFIRMED_HEARING)).doesNotThrowAnyException();
        server.verify();
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) accepted for caseUrn 12GD3456789 (HTTP 202)")
                .doesNotContain("B01LY", "2026-07-15");
    }

    @Test
    void shouldThrowWithLibrasStatusWhenLibraFails(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/confirmedHearing")).andRespond(withStatus(INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> client.confirmHearing(CONFIRMED_HEARING))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isEqualTo(500));
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) failed for caseUrn 12GD3456789 with HTTP 500");
    }

    // only a 2xx is accepted; the JDK client doesn't follow redirects, so a 3xx arrives here
    @Test
    void shouldThrowForRedirect() {
        server.expect(requestTo(BASE_URL + "/confirmedHearing")).andRespond(withStatus(FOUND));

        assertThatThrownBy(() -> client.confirmHearing(CONFIRMED_HEARING))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isEqualTo(302));
    }

    // constitution IV: an error body can echo payload values, so it must never be logged
    @Test
    void shouldNotLogTheErrorBody(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/confirmedHearing")).andRespond(withStatus(BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"errorDescription\":\"forename Edward is invalid\"}"));

        assertThatThrownBy(() -> client.confirmHearing(CONFIRMED_HEARING))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isEqualTo(400));
        assertThat(output.getAll()).contains("12GD3456789").contains("HTTP 400").doesNotContain("Edward");
    }

    // a transport failure logs the caseUrn and the exception class only: no message, root cause or stack trace
    @Test
    void failedCallbackWithoutHttpResponseShouldThrowNoResponseAndLogTheExceptionClassOnly(final CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/confirmedHearing")).andRespond(request -> {
            throw new java.net.ConnectException("Connection refused");
        });

        assertThatThrownBy(() -> client.confirmHearing(CONFIRMED_HEARING))
                .isInstanceOfSatisfying(LibraCallException.class, e -> assertThat(e.getLibraStatus()).isNull());
        assertThat(output.getAll())
                .contains("Libra confirmedHearing callback (via APIM) failed for caseUrn 12GD3456789: ResourceAccessException")
                .doesNotContain("Connection refused")
                .doesNotContain("at uk.gov.hmcts.cp.client.LibraClient.confirmHearing")
                .doesNotContain("B01LY", "2026-07-15");
    }
}

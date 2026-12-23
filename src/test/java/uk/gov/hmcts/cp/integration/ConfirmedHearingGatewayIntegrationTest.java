package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import uk.gov.hmcts.cp.support.OwnContract;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Feature 007 (contracts/gateway-confirmed-hearing-forward.md): {@code POST /confirmedHearing} from the workflow →
 * controller → LibraClient → WireMock (as APIM), end to end. The gateway forwards the body unchanged with the
 * subscription key, answers 200 when APIM accepts, 400 for a body that fails the contract (no APIM call), and
 * one status per failure kind (workflow feature 008) when APIM fails or does not answer. APIM's error body is never logged.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert") // MockMvc andExpect() calls are assertions
class ConfirmedHearingGatewayIntegrationTest {

    private static final String SUBSCRIPTION_KEY = "it-subscription-key";
    private static final int READ_TIMEOUT_MS = 500;
    private static final String CONFIRMED_HEARING_PATH = "/confirmedHearing";
    private static final String CONFIRMED_HEARING = """
            {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY01","dateOfHearing":"2026-07-15","timeOfHearing":"10:30"}""";
    /**
     * HTTP/1.1 only, as in {@link GatewayIntegrationTestBase}: the JDK client upgrades plain http to HTTP/2 (h2c), and
     * WireMock then resets the stream of a POST whose body is streamed. Real APIM negotiates HTTP/2 over TLS, so this is
     * a stub limitation, not gateway behaviour.
     */
    private static final WireMockServer APIM = new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));

    static {
        APIM.start();
    }

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void apimProperties(final DynamicPropertyRegistry registry) {
        registry.add("cp.libra.apim-base-url", APIM::baseUrl);
        registry.add("cp.libra.apim-subscription-key", () -> SUBSCRIPTION_KEY);
        registry.add("cp.libra.read-timeout-ms", () -> READ_TIMEOUT_MS);
    }

    @AfterEach
    void resetStubs() {
        APIM.resetAll();
    }

    @AfterAll
    static void stopApim() {
        APIM.stop();
    }

    @Test
    void validConfirmationShouldBeForwardedUnchangedWithTheSubscriptionKey(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isOk());

        APIM.verify(1, postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH))
                .withHeader("Ocp-Apim-Subscription-Key", equalTo(SUBSCRIPTION_KEY))
                .withRequestBody(equalToJson(CONFIRMED_HEARING, false, false)));
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) accepted for caseUrn 12GD3456789 (HTTP 200)")
                .doesNotContain("B01LY01\"", "2026-07-15\"");
    }

    @Test
    void missingFieldShouldReturn400WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMED_HEARING.replace("\"caseUrn\":\"12GD3456789\",", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"))
                .andExpect(result -> assertThat(OwnContract.violations("ErrorResponse",
                        result.getResponse().getContentAsString())).isEmpty());

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    @Test
    void apim500ShouldBecome503NotDeliveredWithLibrasStatusAndNotLogTheErrorBody(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH))
                .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/json")
                        .withBody("{\"errorCode\":\"E500\",\"errorDescription\":\"defendant Edward Harrison\"}")));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIBRA_NOT_DELIVERED"))
                .andExpect(jsonPath("$.details.libraStatus").value(500))
                .andExpect(result -> assertThat(OwnContract.violations("ErrorResponse",
                        result.getResponse().getContentAsString())).isEmpty());

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).as("no retry").hasSize(1);
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) failed for caseUrn 12GD3456789 with HTTP 500")
                .doesNotContain("Edward");
    }

    @Test
    void noAnswerFromApimShouldBecome504OutcomeUnknownWithANullLibraStatus(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH))
                .willReturn(aResponse().withStatus(200).withFixedDelay(READ_TIMEOUT_MS * 4)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("LIBRA_OUTCOME_UNKNOWN"))
                .andExpect(jsonPath("$.details", org.hamcrest.Matchers.hasKey("libraStatus")))
                .andExpect(jsonPath("$.details.libraStatus").value(org.hamcrest.Matchers.nullValue()));

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).as("no retry").hasSize(1);
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) failed for caseUrn 12GD3456789:");
    }

    // any 2xx from APIM is accepted, as the listener's confirmHearing always did (APIM may answer 202)
    @Test
    void apimAcceptedShouldAnswer200(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(202)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isOk());
        assertThat(output.getAll()).contains("Libra confirmedHearing callback (via APIM) accepted for caseUrn 12GD3456789 (HTTP 202)");
    }

    @Test
    void malformedBodyShouldReturn400WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content("{\"caseUrn\": not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    @Test
    void wrongContentTypeShouldBe415WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.TEXT_PLAIN).content(CONFIRMED_HEARING))
                .andExpect(status().isUnsupportedMediaType());

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    // the date must be a real date (format: date): an invalid one is rejected before APIM
    @Test
    void invalidDateShouldReturn400WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMED_HEARING.replace("2026-07-15", "15/07/2026")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    // an unknown extra field is not part of the contract model: dropped, the four fields are forwarded
    @Test
    void unknownFieldShouldNotBeForwarded() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMED_HEARING.replace("{", "{\"extra\":\"x\",")))
                .andExpect(status().isOk());

        APIM.verify(1, postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)).withRequestBody(equalToJson(CONFIRMED_HEARING, false, false)));
    }

    // APIM refusing the subscription key (401) is a refusal: 422 LIBRA_REJECTED with the status, no retry
    @Test
    void apimUnauthorisedShouldBecome422RejectedWithItsStatus() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(401)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("LIBRA_REJECTED"))
                .andExpect(jsonPath("$.details.libraStatus").value(401));
        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).hasSize(1);
    }

    @Test
    void emptyBodyShouldReturn400WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    // a null required field is rejected like a missing one
    @Test
    void nullRequiredFieldShouldReturn400WithoutCallingApim() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMED_HEARING.replace("\"10:30\"", "null")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo(CONFIRMED_HEARING_PATH)))).isEmpty();
    }

    // ---- Workflow feature 008 (contracts/gateway-failure-responses.md; tasks T057): every failure answer ----

    @Test
    void apim400ShouldBecome422Rejected() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(400)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("LIBRA_REJECTED"))
                .andExpect(jsonPath("$.details.libraStatus").value(400))
                .andExpect(result -> assertThat(OwnContract.violations("ErrorResponse",
                        result.getResponse().getContentAsString())).isEmpty());
    }

    // a redirect is not followed: refused, so rejected
    @Test
    void apimRedirectShouldBecome422Rejected() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", "https://elsewhere")));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("LIBRA_REJECTED"))
                .andExpect(jsonPath("$.details.libraStatus").value(302));
    }

    // throttled: it did not reach Libra
    @Test
    void apim429ShouldBecome503NotDelivered() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(429)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIBRA_NOT_DELIVERED"))
                .andExpect(jsonPath("$.details.libraStatus").value(429));
    }

    // Libra's 503 itself: not delivered, its own status kept in the details (constitution I)
    @Test
    void apim503ShouldBecome503NotDeliveredWithLibrasStatus() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(503)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.details.libraStatus").value(503));
    }

    // workflow feature 008 review: the real client (not a mocked exception): APIM accepts the request, then the connection
    // breaks before an answer: Libra may have it, so outcome unknown, never "not delivered"
    @Test
    void connectionResetAfterSendingShouldBecome504OutcomeUnknown() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("LIBRA_OUTCOME_UNKNOWN"))
                .andExpect(jsonPath("$.details.libraStatus").value(org.hamcrest.Matchers.nullValue()));
    }

    // workflow feature 008 review (decision 2026-12-22): APIM gives up before the gateway, so a slow Libra shows up as an
    // APIM 504; Libra may still process it, so it is outcome unknown (504), never "not delivered" (no resend)
    @Test
    void apim504ShouldBecome504OutcomeUnknownWithItsStatus() throws Exception {
        APIM.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(504)));

        mockMvc.perform(MockMvcRequestBuilders.post(CONFIRMED_HEARING_PATH).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("LIBRA_OUTCOME_UNKNOWN"))
                .andExpect(jsonPath("$.details.libraStatus").value(504));
    }
}

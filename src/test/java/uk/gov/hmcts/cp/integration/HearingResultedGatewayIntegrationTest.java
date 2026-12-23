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
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.client.LibraClient;
import uk.gov.hmcts.cp.support.HearingResultedFixtures;
import uk.gov.hmcts.cp.support.OwnContract;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Controller → LibraClient → WireMock (as APIM), end to end (constitution Principle VII). It also asserts
 * that no request PII or response bank details reach the logs (Principle IV, FR-017).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert") // MockMvc andExpect() calls are assertions
class HearingResultedGatewayIntegrationTest {

    private static final String SUBSCRIPTION_KEY = "it-subscription-key";
    private static final int READ_TIMEOUT_MS = 500;
    private static final WireMockServer APIM = new WireMockServer(wireMockConfig().dynamicPort());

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
    void successShouldPassLibraBodyThroughUnchanged(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .withHeader("Ocp-Apim-Subscription-Key", equalTo(SUBSCRIPTION_KEY))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(HearingResultedFixtures.responseJson())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isOk())
                .andExpect(content().json(HearingResultedFixtures.responseJson()))
                .andExpect(result -> assertThat(OwnContract.violations("HearingResultedResponse",
                        result.getResponse().getContentAsString())).isEmpty());

        APIM.verify(postRequestedFor(urlEqualTo("/hearingResulted"))
                .withRequestBody(equalToJson(HearingResultedFixtures.requestJson(), true, false))); // nowsDataItems is a set: order-free, no extra fields
        assertNoPiiLogged(output);
    }

    @Test
    void libra404ShouldBecome422RejectedWithDetails(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                        .withBody("{\"errorCode\":\"E404\",\"errorDescription\":\"No GoB enforcement record\"}")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("LIBRA_REJECTED"))
                .andExpect(jsonPath("$.details.libraStatus").value(404))
                .andExpect(jsonPath("$.details.errorCode").value("E404"))
                .andExpect(result -> assertThat(OwnContract.violations("ErrorResponse",
                        result.getResponse().getContentAsString())).isEmpty());
        assertNoPiiLogged(output);
    }

    @Test
    void apimSlowerThanReadTimeoutShouldBecome504OutcomeUnknown(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withFixedDelay(READ_TIMEOUT_MS * 4)
                        .withHeader("Content-Type", "application/json").withBody(HearingResultedFixtures.responseJson())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("LIBRA_OUTCOME_UNKNOWN"))
                // no response: libraStatus is sent as null (outcome at GOB unknown), not left out
                .andExpect(jsonPath("$.details", org.hamcrest.Matchers.hasKey("libraStatus")))
                .andExpect(jsonPath("$.details.libraStatus").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(result -> assertThat(OwnContract.violations("ErrorResponse",
                        result.getResponse().getContentAsString())).isEmpty());
        assertThat(APIM.findAll(postRequestedFor(urlEqualTo("/hearingResulted")))).as("no retry").hasSize(1);
        assertThat(output.getAll()).contains("Libra hearingResulted (via APIM) got no response for caseUrn E012345678");
        assertNoPiiLogged(output);
    }

    @Test
    void emptyLibraReplyObjectShouldNotGainNullFields() throws Exception {
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"caseUrn\":\"E012345678\",\"timestamp\":\"2026-05-03T14:30:00Z\",\"nowsDataItems\":{}}")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("null"))));
    }

    // CIMD-4611: a request with no nowsDataRequest (no result code needs NOWS data) and Libra's reply without
    // nowsDataItems (contract v0.6.0) is a success, not INVALID_RESPONSE (it was reported to the workflow as a 502)
    @Test
    void replyWithoutNowsDataItemsShouldBeAcceptedWhenNoneWereRequested() throws Exception {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.remove("nowsDataRequest");
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"caseUrn\":\"E012345678\",\"timestamp\":\"2026-05-03T14:30:00Z\"}")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.caseUrn").value("E012345678"))
                .andExpect(jsonPath("$.nowsDataItems").doesNotExist());
        assertThat(APIM.findAll(postRequestedFor(urlEqualTo("/hearingResulted"))))
                .singleElement().satisfies(sent -> assertThat(sent.getBodyAsString()).doesNotContain("nowsDataRequest"));
    }

    // CIMD-4251 AC2: with no payment terms result the workflow omits paymentTerms (optional in the contract, as in Libra
    // v0.6.0); the gateway forwards the request to APIM unchanged
    @Test
    void requestWithoutPaymentTermsShouldBeForwardedUnchanged(final CapturedOutput output) throws Exception {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        assertThat(request.has("paymentTerms")).as("fixture has paymentTerms to remove").isTrue();
        request.remove("paymentTerms");
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(HearingResultedFixtures.responseJson())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk())
                .andExpect(content().json(HearingResultedFixtures.responseJson()));

        APIM.verify(postRequestedFor(urlEqualTo("/hearingResulted"))
                .withRequestBody(equalToJson(request.toString(), true, false)));
        assertThat(APIM.findAll(postRequestedFor(urlEqualTo("/hearingResulted"))))
                .singleElement().satisfies(sent -> assertThat(sent.getBodyAsString()).doesNotContain("paymentTerms"));
        assertNoPiiLogged(output);
    }

    // CIMD-4251 (Libra v0.8.0): a full payment terms block (instalmentFrequency, decimal amounts, lump sum) survives the
    // gateway's model round trip unchanged
    @Test
    void requestWithFullPaymentTermsBlockShouldBeForwardedUnchanged() throws Exception {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.set("paymentTerms", uk.gov.hmcts.cp.client.LibraClient.JSON.readTree("""
                {"instalmentFrequency":"F","paymentDueDate":"2031-04-11","instalmentAmount":31.29,"lumpSum":2500.37,
                "paymentCardRequested":"Y","parentToPay":"N"}"""));
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(HearingResultedFixtures.responseJson())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk());

        APIM.verify(postRequestedFor(urlEqualTo("/hearingResulted"))
                .withRequestBody(equalToJson(request.toString(), true, false)));
    }

    // explicit JSON nulls for optional blocks and fields are accepted, and never forwarded to Libra as nulls
    // (Libra's schemas are additionalProperties: false and not nullable)
    @Test
    void explicitNullOptionalValuesShouldNotBeForwardedAsNulls() throws Exception {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.putNull("employerDetails");
        request.putNull("parentGuardianDetails");
        request.putNull("paymentTerms");
        request.putNull("nowsDataRequest");
        ((ObjectNode) request.get("defendantDetails")).putNull("organisationName");
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"caseUrn\":\"E012345678\",\"timestamp\":\"2026-05-03T14:30:00Z\"}")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk());

        assertThat(APIM.findAll(postRequestedFor(urlEqualTo("/hearingResulted")))).singleElement().satisfies(sent ->
                assertThat(sent.getBodyAsString()).doesNotContain("null", "employerDetails", "parentGuardianDetails", "paymentTerms",
                        "nowsDataRequest", "organisationName"));
    }

    // documented (workflow research.md open item 16): unknown request fields are dropped, not rejected and not forwarded.
    // Includes the pre-v0.6.0 name PaymentTerms.paymentTerms (now instalmentFrequency, CIMD-4251): a caller still sending
    // it gets a 200 but Libra receives no frequency
    @Test
    void unknownRequestFieldsShouldBeDroppedNotForwarded() throws Exception {
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.put("synthUnknownTopLevel", "x");
        ((ObjectNode) request.get("paymentTerms")).put("paymentTerms", "W");
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(HearingResultedFixtures.responseJson())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk());

        APIM.verify(postRequestedFor(urlEqualTo("/hearingResulted"))
                .withRequestBody(equalToJson(HearingResultedFixtures.requestJson(), true, false)));
    }

    // Libra's errorDescription can quote payload values: returned to the workflow in details, never logged
    @Test
    void libraErrorDescriptionShouldBeReturnedButNotLogged(final CapturedOutput output) throws Exception {
        APIM.stubFor(post(urlEqualTo("/hearingResulted"))
                .willReturn(aResponse().withStatus(400).withHeader("Content-Type", "application/json")
                        .withBody("{\"errorCode\":\"E400\",\"errorDescription\":\"surname Synthsurname too long\"}")));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/hearingResulted")
                        .contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.details.libraStatus").value(400))
                .andExpect(jsonPath("$.details.errorDescription").value("surname Synthsurname too long"));
        assertThat(output.getAll()).contains("failed for caseUrn E012345678 with HTTP 400 (E400)").doesNotContain("Synthsurname");
        assertNoPiiLogged(output);
    }

    private static void assertNoPiiLogged(final CapturedOutput output) {
        assertThat(output.getAll())
                .contains("E012345678") // caseUrn is logged: the correlation key, not PII
                .doesNotContain("Edward", "Harrison", "2002-01-10", "NH195839C", "1 High Street", "N17 6RT",
                        "10246456", "148941");
    }
}

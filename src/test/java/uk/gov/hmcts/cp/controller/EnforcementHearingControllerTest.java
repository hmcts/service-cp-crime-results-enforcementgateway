package uk.gov.hmcts.cp.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.cp.client.LibraCallException;
import uk.gov.hmcts.cp.client.LibraClient;
import uk.gov.hmcts.cp.config.EnforcementFlag;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.openapi.model.HearingResultedResponse;
import uk.gov.hmcts.cp.support.HearingResultedFixtures;
import uk.gov.hmcts.cp.support.OwnContract;

import java.io.IOException;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(EnforcementHearingController.class)
@Import(EnforcementFlag.class) // on in test contexts (src/test/resources/config/application.properties)
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert") // MockMvc andExpect() calls are assertions
class EnforcementHearingControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LibraClient libraClient;

    @Test
    void validRequestShouldReturnLibraResponseUnchanged() throws Exception {
        when(libraClient.resultHearing(any())).thenReturn(
                LibraClient.JSON.readValue(HearingResultedFixtures.responseJson(), HearingResultedResponse.class));

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isOk())
                .andExpect(content().json(HearingResultedFixtures.responseJson()));
    }

    @Test
    void missingCaseUrnShouldReturn400() throws Exception {
        final String body = HearingResultedFixtures.requestJson().replace("\"caseUrn\": \"E012345678\",", "");

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));
        verifyNoInteractions(libraClient);
    }

    // contract 0.2.0 (CIMD-4530): any CP result code of up to 10 characters is passed on to Libra
    @Test
    void anyResultCodeOfUpTo10CharactersShouldBeSentToLibra() throws Exception {
        when(libraClient.resultHearing(any())).thenReturn(
                LibraClient.JSON.readValue(HearingResultedFixtures.responseJson(), HearingResultedResponse.class));
        final String body = HearingResultedFixtures.requestJson().replace("\"resultCode\": \"SC\"", "\"resultCode\": \"XYZ1234567\"");

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    @Test
    void resultCodeLongerThan10CharactersShouldReturn400() throws Exception {
        final String body = HearingResultedFixtures.requestJson().replace("\"resultCode\": \"SC\"", "\"resultCode\": \"XYZ12345678\"");

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));
        verifyNoInteractions(libraClient);
    }

    @Test
    void libraRefusalShouldReturn422WithLibraDetails() throws Exception {
        when(libraClient.resultHearing(any())).thenThrow(LibraCallException.fromResponse(404,
                "{\"errorCode\":\"E1\",\"errorDescription\":\"not found\"}"));

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("LIBRA_REJECTED"))
                .andExpect(jsonPath("$.details.libraStatus").value(404))
                .andExpect(jsonPath("$.details.errorCode").value("E1"))
                .andExpect(jsonPath("$.details.errorDescription").value("not found"));
    }

    @Test
    void wrongContentTypeShouldBe415Not500() throws Exception {
        mockMvc.perform(post("/hearingResulted").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(libraClient);
    }

    // ---- Feature 007: POST /confirmedHearing is now exposed as a pure forward (research R7) ----

    private static final String CONFIRMED_HEARING_JSON =
            "{\"caseUrn\":\"E012345678\",\"courtHearingLocation\":\"B01LY00\",\"dateOfHearing\":\"2026-05-03\",\"timeOfHearing\":\"10:00\"}";

    @Test
    void confirmedHearingShouldBeForwardedUnchangedAndAnswer200() throws Exception {
        mockMvc.perform(post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING_JSON))
                .andExpect(status().isOk());

        final ArgumentCaptor<ConfirmedHearing> sent = ArgumentCaptor.forClass(ConfirmedHearing.class);
        verify(libraClient).confirmHearing(sent.capture());
        assertThat(sent.getValue()).isEqualTo(new ConfirmedHearing().caseUrn("E012345678").courtHearingLocation("B01LY00")
                .dateOfHearing(LocalDate.parse("2026-05-03")).timeOfHearing("10:00"));
    }

    @Test
    void confirmedHearingWithAMissingFieldShouldReturn400WithoutCallingLibra() throws Exception {
        mockMvc.perform(post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMED_HEARING_JSON.replace("\"caseUrn\":\"E012345678\",", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));
        verifyNoInteractions(libraClient);
    }

    @Test
    void confirmedHearingLibraFailureShouldPropagateToTheHandlerAs503NotDelivered() throws Exception {
        doThrow(new LibraCallException(500, null, null, LibraCallException.Kind.NOT_DELIVERED, null)).when(libraClient).confirmHearing(any());

        mockMvc.perform(post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING_JSON))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIBRA_NOT_DELIVERED"))
                .andExpect(jsonPath("$.details.libraStatus").value(500));
    }

    // the 400 body is the fixed contract error: no field names, values or parser messages from the request (FR-017)
    @Test
    void invalidPayloadShouldReturnTheContractErrorBodyWithoutEchoingTheRequest() throws Exception {
        final String tooLongForename = "Synthforename" + "x".repeat(30);
        final String body = HearingResultedFixtures.requestJson().replace("\"forename\": \"Edward\"", "\"forename\": \"" + tooLongForename + "\"");

        final String response = mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"))
                .andExpect(jsonPath("$.message").value("Request does not match the HearingResultedRequest contract"))
                .andExpect(jsonPath("$.details").isEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        assertThat(OwnContract.violations("ErrorResponse", response)).isEmpty();
        assertThat(response).doesNotContain(tooLongForename, "forename", "defendantDetails", "E012345678");
        verifyNoInteractions(libraClient);
    }

    // validation cascades from the request body into nested blocks and list items (generated @Valid)
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "nested block field too long|\"address1\": \"1 High Street\"|\"address1\": \"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"",
        "required nested field missing|\"prosecutorDefendantId\": \"1234567890\",|",
        "required field explicitly null|\"caseUrn\": \"E012345678\"|\"caseUrn\": null",
        "results empty|\"results\": [|\"results\": [], \"ignored\": [",
        "paymentTerms required sub-field missing|\"paymentDueDate\": \"2026-05-03\",|",
        "paymentTerms instalmentFrequency not W, M or F|\"paymentDueDate\"|\"instalmentFrequency\": \"Q\", \"paymentDueDate\"",
        "paymentTerms enforcementOverride over 6|\"paymentDueDate\"|\"enforcementOverride\": \"TSTOVR7\", \"paymentDueDate\"",
        "paymentCardRequested lower case|\"paymentCardRequested\": \"N\"|\"paymentCardRequested\": \"n\"",
        "prisonSentenceIndicator not Y or N|\"prisonSentenceIndicator\": \"N\"|\"prisonSentenceIndicator\": \"X\"",
        "unknown NOWS data item|\"Account Balance\"|\"Account Balances\"",
        "empty nowsDataItems|\"nowsDataItems\": [|\"nowsDataItems\": [], \"ignored\": [",
        "date not ISO|\"dateOfHearing\": \"2026-05-03\"|\"dateOfHearing\": \"03/05/2026\"",
        "object where a list is expected|\"results\": [|\"results\": {\"resultCode\": \"SC\"}, \"ignored\": [",
        "courtHearingLocation over 7|\"courtHearingLocation\": \"B01LY00\"|\"courtHearingLocation\": \"B01LY000\""
    })
    void contractViolationShouldReturn400WithoutCallingLibra(final String name, final String from, final String to) throws Exception {
        final String request = HearingResultedFixtures.requestJson();
        assertThat(request).as("fixture contains the text to replace").contains(from);
        final String body = request.replace(from, to == null ? "" : to);

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"));
        verifyNoInteractions(libraClient);
    }

    @ParameterizedTest(name = "body: [{0}]")
    @ValueSource(strings = {"", "{", "[]", "null", "{\"caseUrn\": \"E012345678\"", "not json"})
    void emptyOrMalformedBodyShouldReturn400(final String body) throws Exception {
        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PAYLOAD"))
                .andExpect(jsonPath("$.message").value("Request does not match the HearingResultedRequest contract"));
        verifyNoInteractions(libraClient);
    }

    // CIMD-4251 AC2: paymentTerms is optional; the request reaches Libra without it
    @Test
    void requestWithoutPaymentTermsShouldReachLibraWithoutThem() throws Exception {
        when(libraClient.resultHearing(any())).thenReturn(
                LibraClient.JSON.readValue(HearingResultedFixtures.responseJson(), HearingResultedResponse.class));
        final ObjectNode request = (ObjectNode) LibraClient.JSON.readTree(HearingResultedFixtures.requestJson());
        request.remove("paymentTerms");

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isOk());

        final ArgumentCaptor<HearingResultedRequest> sent = ArgumentCaptor.forClass(HearingResultedRequest.class);
        verify(libraClient).resultHearing(sent.capture());
        assertThat(sent.getValue().getPaymentTerms()).isNull();
        assertThat(sent.getValue().getCaseUrn()).isEqualTo("E012345678");
    }

    // no response from APIM (timeout, connection refused): libraStatus is present and null, so the workflow can tell
    @Test
    void libraNoResponseShouldReturn504OutcomeUnknownWithNullLibraStatus() throws Exception {
        when(libraClient.resultHearing(any())).thenThrow(LibraCallException.noResponse(new IOException("timed out")));

        final String response = mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON)
                        .content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error").value("LIBRA_OUTCOME_UNKNOWN"))
                .andExpect(jsonPath("$.message").value("Libra hearing-result call failed (no response)"))
                .andExpect(jsonPath("$.details", hasKey("libraStatus")))
                .andExpect(jsonPath("$.details.libraStatus").value(nullValue()))
                .andExpect(jsonPath("$.details.errorCode").value(nullValue()))
                .andReturn().getResponse().getContentAsString();

        assertThat(OwnContract.violations("ErrorResponse", response)).isEmpty();
        assertThat(response).doesNotContain("timed out");
    }

    @Test
    void libraAcceptedButInvalidReplyShouldBe502WithStatus200() throws Exception {
        when(libraClient.resultHearing(any())).thenThrow(LibraCallException.invalidResponse(200, "empty response body"));

        mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON).content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.details.libraStatus").value(200))
                .andExpect(jsonPath("$.details.errorCode").value("INVALID_RESPONSE"));
    }

    // ---- Workflow feature 008 (contracts/gateway-failure-responses.md; tasks T056): postConfirmedHearing per kind ----

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"NOT_DELIVERED,503", "REJECTED,422", "OUTCOME_UNKNOWN,504"})
    void confirmedHearingFailureShouldBeAnsweredPerKind(final LibraCallException.Kind kind, final int status) throws Exception {
        doThrow(new LibraCallException(null, null, null, kind, null)).when(libraClient).confirmHearing(any());

        mockMvc.perform(post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING_JSON))
                .andExpect(status().is(status))
                .andExpect(jsonPath("$.error").value("LIBRA_" + kind));
    }
}

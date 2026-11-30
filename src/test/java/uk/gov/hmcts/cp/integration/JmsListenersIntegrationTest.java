package uk.gov.hmcts.cp.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.listener.DefaultMessageListenerContainer;
import org.springframework.jms.listener.MessageListenerContainer;

import java.util.Collection;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The event-driven confirmedHearing flow end to end (workflow research.md R25): a Listing public event
 * on {@code public.event} → the durable, selector-filtered allocation subscription → the Progression
 * lookup (WireMock) → the APIM callback (WireMock).
 */
@ExtendWith(OutputCaptureExtension.class)
class JmsListenersIntegrationTest extends GatewayIntegrationTestBase {

    private static final String CASE_ID = "5b1f6c1e-1111-4a2b-9c3d-000000000001";
    private static final String CONFIRMED_EVENT = """
            {"confirmedHearing":{"courtCentre":{"code":"B01LY00"},"hearingDays":[{"sittingDay":"2026-07-15T09:30:00.000Z"}],\
            "prosecutionCases":[{"id":"%s"}]},"sendNotificationToParties":true}""".formatted(CASE_ID);
    private static final String EXPECTED_CALLBACK = """
            {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY00","dateOfHearing":"2026-07-15","timeOfHearing":"10:30"}""";

    @Autowired
    private JmsListenerEndpointRegistry listenerRegistry;

    @Test
    void everyListenerShouldBeConnectedToTheBroker() {
        final Collection<MessageListenerContainer> containers = listenerRegistry.getListenerContainers();

        // the hearing-allocation listener only (the connectivity logger was removed before release)
        assertThat(containers).hasSize(1);
        await().atMost(PROCESSING_TIMEOUT).untilAsserted(() -> assertThat(containers).allSatisfy(container ->
                assertThat(((DefaultMessageListenerContainer) container).isRegisteredWithDestination()).isTrue()));
    }

    @Test
    void hearingConfirmedForAnEnforcementCaseShouldSendOneCallback(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).withHeader("Ocp-Apim-Subscription-Key", equalTo(SUBSCRIPTION_KEY))
                .willReturn(aResponse().withStatus(200)));

        publish(HEARING_CONFIRMED, CONFIRMED_EVENT);
        awaitProcessed();

        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(equalToJson(EXPECTED_CALLBACK).match(callback.getBodyAsString()).isExactMatch()).isTrue());
        // what QA looks for: the event arrived, and APIM accepted the callback; never the event's data
        assertThat(output.getAll())
                .contains("Hearing allocation event received: name=" + HEARING_CONFIRMED)
                .contains("Libra confirmedHearing callback (via APIM) accepted for caseUrn 12GD3456789 (HTTP 200)")
                .doesNotContain("\"sittingDay\"", "B01LY00\"");
    }

    @Test
    void hearingListedShouldNotBeConsumedByTheAllocationListener() {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        publish("public.listing.hearing-listed", CONFIRMED_EVENT);
        awaitProcessed();

        assertThat(confirmedHearingCallbacks()).isEmpty();
    }

    @Test
    void malformedMessageShouldNotStopTheNextEvent(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        publish(HEARING_CONFIRMED, "{\"confirmedHearing\": not-json");
        publish(HEARING_CONFIRMED, CONFIRMED_EVENT);
        awaitProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll()).contains("Failed to process " + HEARING_CONFIRMED + " event");
    }

    // a non-text message is logged and dropped, not rolled back and redelivered (constitution V)
    @Test
    void nonTextMessageShouldBeLoggedOnceAndNotStopTheNextEvent(final CapturedOutput output) {
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");

        jmsTemplate.send("public.event", session -> {
            final jakarta.jms.BytesMessage message = session.createBytesMessage();
            message.writeBytes(CONFIRMED_EVENT.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            message.setStringProperty("CPPNAME", HEARING_CONFIRMED);
            return message;
        });
        publish(HEARING_CONFIRMED, CONFIRMED_EVENT);
        awaitProcessed();

        assertThat(confirmedHearingCallbacks()).hasSize(1);
        assertThat(output.getAll().split("Failed to process " + HEARING_CONFIRMED + " event", -1)).hasSize(2);
        assertThat(output.getAll()).contains("MessageFormatException");
    }

    // Progression and Reference Data are called with their own configured system users (CJSCPPUID), never another header
    @Test
    void lookupsShouldCarryTheirConfiguredSystemUsers(
            @Value("${cp.progression.query-api.cjscppuid}") final String progressionUser,
            @Value("${cp.referencedata.query-api.cjscppuid}") final String refdataUser) {
        final String roomId = "5b1f6c1e-2222-4a2b-9c3d-000000000002";
        stubProgressionCase(CASE_ID, ENFORCEMENT_OU_CODE, "12GD3456789");
        STUBS.stubFor(get(urlPathEqualTo(REFERENCEDATA_PATH + "/police-opt-courtroom-mappings"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"ouCourtRoomCodes\":[\"B01LY01\"]}")));
        STUBS.stubFor(post(urlEqualTo(CONFIRMED_HEARING_PATH)).willReturn(aResponse().withStatus(200)));

        publish(HEARING_CONFIRMED, CONFIRMED_EVENT.replace("{\"code\":\"B01LY00\"}", "{\"code\":\"B01LY00\",\"roomId\":\"" + roomId + "\"}"));
        awaitProcessed();

        assertThat(progressionUser).isNotEqualTo(refdataUser);
        assertThat(STUBS.findAll(getRequestedFor(urlEqualTo(PROGRESSION_PATH + "/prosecutioncases/" + CASE_ID))))
                .singleElement().satisfies(request -> assertThat(request.getHeader("CJSCPPUID")).isEqualTo(progressionUser));
        assertThat(STUBS.findAll(getRequestedFor(urlPathEqualTo(REFERENCEDATA_PATH + "/police-opt-courtroom-mappings"))
                        .withQueryParam("courtRoomUuid", equalTo(roomId))))
                .singleElement().satisfies(request -> assertThat(request.getHeader("CJSCPPUID")).isEqualTo(refdataUser));
        assertThat(confirmedHearingCallbacks()).singleElement().satisfies(callback ->
                assertThat(callback.getBodyAsString()).contains("\"courtHearingLocation\":\"B01LY01\""));
    }
}

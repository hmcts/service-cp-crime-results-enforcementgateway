package uk.gov.hmcts.cp.integration;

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
import uk.gov.hmcts.cp.support.HearingResultedFixtures;
import uk.gov.hmcts.cp.support.OwnContract;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /hearingResulted} when nothing listens at the APIM address (connection refused): 503
 * {@code LIBRA_NOT_DELIVERED} (workflow feature 008, CIMD-4635: the connection was never opened, so Libra certainly did
 * not get it and the workflow may retry) with {@code libraStatus} null (no response), a contract-valid
 * {@code ErrorResponse}, and no PII, exception message or stack trace in the log.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert") // MockMvc andExpect() calls are assertions
class HearingResultedApimUnreachableIntegrationTest {

    private static final int CLOSED_PORT = closedPort();

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void apimProperties(final DynamicPropertyRegistry registry) {
        registry.add("cp.libra.apim-base-url", () -> "http://localhost:" + CLOSED_PORT);
        registry.add("cp.libra.apim-subscription-key", () -> "it-subscription-key");
        registry.add("cp.libra.connect-timeout-ms", () -> 1000);
    }

    @Test
    void connectionRefusedShouldBecome503NotDeliveredWithoutLibraStatus(final CapturedOutput output) throws Exception {
        final String body = mockMvc.perform(post("/hearingResulted").contentType(MediaType.APPLICATION_JSON)
                        .content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIBRA_NOT_DELIVERED"))
                .andExpect(jsonPath("$.message").value("Libra hearing-result call failed (no response)"))
                .andExpect(jsonPath("$.details", hasKey("libraStatus")))
                .andExpect(jsonPath("$.details.libraStatus").value(nullValue()))
                .andExpect(jsonPath("$.details.errorCode").value(nullValue()))
                .andReturn().getResponse().getContentAsString();

        assertThat(OwnContract.violations("ErrorResponse", body)).isEmpty();
        assertThat(output.getAll())
                .contains("Libra hearingResulted (via APIM) got no response for caseUrn E012345678: ResourceAccessException")
                .doesNotContain("Connection refused")
                .doesNotContain("Edward", "Harrison", "2002-01-10", "NH195839C", "1 High Street", "N17 6RT");
    }

    // workflow feature 008 (tasks T057): the confirmed-hearing forward answers the same way when APIM cannot be reached
    @Test
    void confirmedHearingWithApimUnreachableShouldBecome503NotDelivered() throws Exception {
        mockMvc.perform(post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"caseUrn\":\"12GD3456789\",\"courtHearingLocation\":\"B01LY00\",\"dateOfHearing\":\"2026-07-15\","
                                + "\"timeOfHearing\":\"10:00\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIBRA_NOT_DELIVERED"))
                .andExpect(jsonPath("$.details.libraStatus").value(nullValue()));
    }

    /** A local port with nothing listening on it. */
    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

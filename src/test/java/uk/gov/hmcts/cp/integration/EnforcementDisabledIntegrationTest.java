package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import uk.gov.hmcts.cp.support.HearingResultedFixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Workflow feature 008 (FR-028, tasks T005): with the umbrella enforcement feature flag off, both endpoints answer 503
 * {@code ENFORCEMENT_DISABLED} and APIM is not called; the startup line says {@code enforcement=off}. (With the flag on,
 * the other integration tests run unchanged.) Own context, separate from {@link GatewayIntegrationTestBase}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "cp.enforcement.enabled=false")
@SuppressWarnings("PMD.UnitTestShouldIncludeAssert") // MockMvc andExpect() calls are assertions
class EnforcementDisabledIntegrationTest {

    private static final WireMockServer APIM = new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));
    private static final String CONFIRMED_HEARING = """
            {"caseUrn":"12GD3456789","courtHearingLocation":"B01LY01","dateOfHearing":"2026-07-15","timeOfHearing":"10:30"}""";

    static {
        APIM.start();
    }

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void apimProperties(final DynamicPropertyRegistry registry) {
        registry.add("cp.libra.apim-base-url", APIM::baseUrl);
        registry.add("cp.libra.apim-subscription-key", () -> "it-subscription-key");
    }

    @AfterAll
    static void stopApim() {
        APIM.stop();
    }

    @Test
    void confirmedHearingShouldBe503AndNotForwarded() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/confirmedHearing").contentType(MediaType.APPLICATION_JSON).content(CONFIRMED_HEARING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ENFORCEMENT_DISABLED"));
        APIM.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void hearingResultedShouldBe503AndNotForwarded() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/hearingResulted").contentType(MediaType.APPLICATION_JSON)
                        .content(HearingResultedFixtures.requestJson()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ENFORCEMENT_DISABLED"));
        APIM.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void theStartupLineShouldSayOff(final CapturedOutput output) {
        assertThat(output.getAll()).contains("enforcement=off");
    }
}

package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

/**
 * {@code POST /hearingResulted} end to end through {@link MockMvc} (workflow research.md R25), with one WireMock server
 * standing in for Azure APIM. Since feature 007 the gateway has no event listener (the hearing confirmed flow moved to
 * the workflow), so there is no broker here.
 *
 * <p>Subclasses must not add their own properties or profiles, so they share one Spring context. The APIM read timeout
 * is shortened here, for the timeout scenarios.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "cp.libra.read-timeout-ms=1000")
public abstract class GatewayIntegrationTestBase {

    /**
     * HTTP/1.1 only: the JDK client upgrades plain http to HTTP/2 (h2c), and WireMock then resets the
     * stream of a second POST on the same connection ("RST_STREAM: Stream cancelled"). Real APIM
     * negotiates HTTP/2 over TLS, so this is a stub limitation, not gateway behaviour.
     */
    protected static final WireMockServer STUBS = new WireMockServer(wireMockConfig().dynamicPort().http2PlainDisabled(true));
    protected static final String SUBSCRIPTION_KEY = "it-subscription-key";
    protected static final String HEARING_RESULTED_PATH = "/hearingResulted";

    static {
        STUBS.start();
        Runtime.getRuntime().addShutdownHook(new Thread(STUBS::stop));
    }

    @Autowired
    protected MockMvc mockMvc;

    @DynamicPropertySource
    static void stubProperties(final DynamicPropertyRegistry registry) {
        registry.add("cp.libra.apim-base-url", STUBS::baseUrl);
        registry.add("cp.libra.apim-subscription-key", () -> SUBSCRIPTION_KEY);
    }

    @AfterEach
    void resetStubs() {
        STUBS.resetAll();
    }
}

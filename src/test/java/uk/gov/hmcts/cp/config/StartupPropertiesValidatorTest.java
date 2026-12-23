package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * States where the pod is pointed (hosts only). Since feature 007 the gateway has no listener and no Progression or
 * Reference Data lookups, so there is no system user to check: it starts with the APIM base URL alone.
 */
@ExtendWith(OutputCaptureExtension.class)
class StartupPropertiesValidatorTest {

    @Test
    void startup_line_should_carry_the_apim_host_only(final CapturedOutput output) {
        assertThatCode(() -> new StartupPropertiesValidator("https://apim.example/enforcement?token=secret", new EnforcementFlag(true)).afterPropertiesSet())
                .doesNotThrowAnyException();

        assertThat(output).contains("Effective configuration. enforcement=on libraApimHost=apim.example")
                .doesNotContain("token=secret").doesNotContain("/enforcement")
                .doesNotContain("hearingAllocationListener").doesNotContain("progressionHost").doesNotContain("brokerHost");
    }

    @Test
    void unset_apim_url_should_start_and_show_as_unknown_host(final CapturedOutput output) {
        assertThatCode(() -> new StartupPropertiesValidator("", new EnforcementFlag(false)).afterPropertiesSet()).doesNotThrowAnyException();
        assertThat(output).contains("enforcement=off").contains("libraApimHost=?");
    }

    @Test
    void unreadable_url_should_show_as_unknown_host() {
        assertThat(StartupPropertiesValidator.hostOf("")).isEqualTo("?");
        assertThat(StartupPropertiesValidator.hostOf(null)).isEqualTo("?");
        assertThat(StartupPropertiesValidator.hostOf("not a url")).isEqualTo("?");
    }
}

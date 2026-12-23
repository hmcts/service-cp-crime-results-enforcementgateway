package uk.gov.hmcts.cp.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.Optional;

/**
 * States, once, where this pod is pointed. Same idea as the enforcement workflow's {@code StartupPropertiesValidator}.
 * Since feature 007 the gateway only forwards to APIM/Libra (the hearing-allocation listener and its Progression and
 * Reference Data lookups moved to the workflow), so there is no system user to check.
 *
 * <p>The startup line carries hosts only, never whole URLs (a path or query can carry a token), and never a credential.
 */
@Slf4j
@Component
public class StartupPropertiesValidator implements InitializingBean {

    private final String libraApimBaseUrl;
    private final EnforcementFlag enforcement;

    public StartupPropertiesValidator(@Value("${cp.libra.apim-base-url:}") final String libraApimBaseUrl,
                                      final EnforcementFlag enforcement) {
        this.libraApimBaseUrl = libraApimBaseUrl;
        this.enforcement = enforcement;
    }

    @Override
    public void afterPropertiesSet() {
        log.info("Effective configuration. enforcement={} libraApimHost={}", enforcement.state(), hostOf(libraApimBaseUrl));
    }

    /** The host of a URL, and nothing else about it; {@code ?} when it can't be read. */
    /* default */ static String hostOf(final String url) {
        Optional<String> host;
        try {
            host = Optional.ofNullable(url).filter(StringUtils::hasText).map(u -> URI.create(u.trim()).getHost());
        } catch (IllegalArgumentException e) {
            host = Optional.empty();
        }
        return host.orElse("?");
    }
}

package uk.gov.hmcts.cp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The umbrella enforcement feature flag (workflow feature 008, FR-028; ADR-007 in the workflow, Proposed): one switch for
 * all CCT-1222 enforcement logic, {@code cp.enforcement.enabled} ({@code ENFORCEMENT_ENABLED}), off by default. While it
 * is off the gateway forwards nothing to Libra: {@code POST /hearingResulted} and {@code POST /confirmedHearing} answer
 * 503 {@code ENFORCEMENT_DISABLED} (interim answer, open question O-5). Read once at startup.
 */
@Component
public class EnforcementFlag {

    /** The setting's name, for conditions and messages. */
    public static final String PROPERTY = "cp.enforcement.enabled";

    private final boolean enabled;

    public EnforcementFlag(@Value("${" + PROPERTY + ":false}") final boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** {@code on} or {@code off}, for the startup line. */
    public String state() {
        return enabled ? "on" : "off";
    }
}

package uk.gov.hmcts.cp.controller;

import java.io.Serial;

/**
 * Thrown by both endpoints while the umbrella enforcement feature flag is off: nothing is forwarded to Libra. Answered
 * 503 {@code ENFORCEMENT_DISABLED} (interim answer, open question O-5).
 */
public class EnforcementDisabledException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public EnforcementDisabledException() {
        super("enforcement is switched off in this environment");
    }
}

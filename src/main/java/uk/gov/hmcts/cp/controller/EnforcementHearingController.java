package uk.gov.hmcts.cp.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.cp.client.LibraClient;
import uk.gov.hmcts.cp.config.EnforcementFlag;
import uk.gov.hmcts.cp.openapi.api.EnforcementHearingApi;
import uk.gov.hmcts.cp.openapi.model.ConfirmedHearing;
import uk.gov.hmcts.cp.openapi.model.HearingResultedRequest;
import uk.gov.hmcts.cp.openapi.model.HearingResultedResponse;

/**
 * Inbound {@code POST /hearingResulted} and {@code POST /confirmedHearing} from
 * service-cp-crime-results-enforcementworkflow. Both are thin pass-throughs (constitution Principle I): the request is
 * validated against the contract (generated Bean Validation) and forwarded to APIM/Libra. {@code /hearingResulted}
 * returns Libra's response unchanged; {@code /confirmedHearing} answers 200 when Libra accepts (feature 007: the workflow
 * now decides which hearings to confirm, research R7). A Libra failure or no answer is a 502 for both
 * ({@code GlobalExceptionHandler}). Access is limited to the workflow by network isolation (FR-018, workflow research.md
 * R21; feature 007 FR-013).
 * <p>
 * One controller for both, because the contract tags both operations {@code enforcement-hearing}, so they are generated
 * into the one {@link EnforcementHearingApi} interface (a second controller implementing it would map
 * {@code /hearingResulted} twice). Named after that interface; it was {@code HearingResultedController} before feature 007.
 */
@RestController
@RequiredArgsConstructor
public class EnforcementHearingController implements EnforcementHearingApi {

    private final LibraClient libraClient;
    private final EnforcementFlag enforcement;

    @Override
    public ResponseEntity<Void> postConfirmedHearing(final ConfirmedHearing confirmedHearing) {
        requireEnforcement();
        libraClient.confirmHearing(confirmedHearing);
        return ResponseEntity.ok().build();
    }

    @Override
    public ResponseEntity<HearingResultedResponse> postHearingResulted(final HearingResultedRequest hearingResultedRequest) {
        requireEnforcement();
        return ResponseEntity.ok(libraClient.resultHearing(hearingResultedRequest));
    }

    /** Feature 008 (FR-028): while the umbrella enforcement feature flag is off, nothing is forwarded to Libra. */
    private void requireEnforcement() {
        if (!enforcement.isEnabled()) {
            throw new EnforcementDisabledException();
        }
    }
}

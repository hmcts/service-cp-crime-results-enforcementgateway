package uk.gov.hmcts.cp.client;

import lombok.Getter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;

/**
 * Libra (via APIM) rejected or failed a call. {@code libraStatus} is null when no HTTP response was received (timeout or
 * transport failure). {@code errorCode}/{@code errorDescription} come from Libra's {@code {errorCode, errorDescription}}
 * error body when one is present.
 *
 * <p>Workflow feature 008 (CIMD-4635, research R2, contracts/gateway-failure-responses.md): every failure carries its
 * {@link Kind}, decided here from the status or the cause, so the caller can tell a request Libra never got (retry)
 * from one it refused or may have processed (do not resend).
 */
@Getter
public class LibraCallException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** errorCode used when Libra returned 2xx with a body that is empty or not a HearingResultedResponse. */
    public static final String INVALID_RESPONSE = "INVALID_RESPONSE";

    /** Why the call failed, and so how the gateway answers (contracts/gateway-failure-responses.md). */
    public enum Kind {
        /** The request certainly did not reach Libra: connection not opened, or Libra/APIM answered 429 or 5xx. */
        NOT_DELIVERED,
        /** Libra or APIM refused it (4xx other than 429), or redirected it (3xx, not followed). */
        REJECTED,
        /** No reply in time, or the connection broke after the request was sent: Libra may have processed it. */
        OUTCOME_UNKNOWN,
        /** Libra answered 2xx with a body that is empty, unreadable or incomplete: it processed the request. */
        INVALID_RESPONSE
    }

    /** APIM's own gateway timeout: Libra may still process the request. */
    private static final int HTTP_GATEWAY_TIMEOUT = 504;

    /** Causes looked at when deciding whether the connection was ever opened (a guard against cyclic causes). */
    private static final int MAX_CAUSE_DEPTH = 10;

    private final Integer libraStatus;
    private final String errorCode;
    private final String errorDescription;
    private final Kind kind;

    public LibraCallException(final Integer libraStatus, final String errorCode, final String errorDescription,
                              final Kind kind, final Throwable cause) {
        super("Libra hearing-result call failed" + (libraStatus == null ? " (no response)" : " with HTTP " + libraStatus), cause);
        this.libraStatus = libraStatus;
        this.errorCode = errorCode;
        this.errorDescription = errorDescription;
        this.kind = kind;
    }

    /**
     * A non-2xx answer: 504 is outcome unknown (APIM's own gateway timeout: APIM gives up at 35 s, before this gateway's
     * 40 s read timeout, so a slow Libra that may still process the request shows up as an APIM 504; workflow feature 008
     * review, developer decision 2026-12-22); 429 and the other 5xx were not handled by Libra (not delivered); any other
     * status is a refusal.
     */
    public static Kind kindOfStatus(final int status) {
        final Kind kind;
        if (status == HTTP_GATEWAY_TIMEOUT) {
            kind = Kind.OUTCOME_UNKNOWN;
        } else if (status == 429 || status >= 500) {
            kind = Kind.NOT_DELIVERED;
        } else {
            kind = Kind.REJECTED;
        }
        return kind;
    }

    /**
     * No answer: not delivered only when the connection was never opened (refused, connect timeout, unknown host);
     * anything else (read timeout, connection reset after sending) may have reached Libra.
     */
    public static Kind kindOfNoResponse(final Throwable cause) {
        Kind kind = Kind.OUTCOME_UNKNOWN;
        Throwable current = cause;
        int depth = 0;
        while (current != null && kind == Kind.OUTCOME_UNKNOWN && depth < MAX_CAUSE_DEPTH) {
            if (neverConnected(current)) {
                kind = Kind.NOT_DELIVERED;
            }
            current = current.getCause();
            depth++;
        }
        return kind;
    }

    private static boolean neverConnected(final Throwable t) {
        // a TLS handshake that fails comes before the request is written (workflow feature 008 review): not delivered
        return t instanceof ConnectException || t instanceof HttpConnectTimeoutException || t instanceof UnknownHostException
                || t instanceof UnresolvedAddressException || t instanceof NoRouteToHostException
                || t instanceof javax.net.ssl.SSLHandshakeException;
    }

    /** Best-effort parse of Libra's error body. A body that isn't Libra JSON keeps only the status. */
    public static LibraCallException fromResponse(final int status, final String body) {
        String errorCode = null;
        String errorDescription = null;
        if (body != null && !body.isBlank()) {
            try {
                final JsonNode json = LibraClient.JSON.readTree(body);
                errorCode = textOrNull(json, "errorCode");
                errorDescription = textOrNull(json, "errorDescription");
            } catch (JacksonException ignored) {
                // not Libra's JSON error shape: keep only the status
            }
        }
        return new LibraCallException(status, errorCode, errorDescription, kindOfStatus(status), null);
    }

    public static LibraCallException invalidResponse(final int status, final String description) {
        return new LibraCallException(status, INVALID_RESPONSE, description, Kind.INVALID_RESPONSE, null);
    }

    public static LibraCallException noResponse(final Throwable cause) {
        return new LibraCallException(null, null, null, kindOfNoResponse(cause), cause);
    }

    private static String textOrNull(final JsonNode json, final String field) {
        final JsonNode node = json.get(field);
        return node == null || node.isNull() ? null : node.asString();
    }
}

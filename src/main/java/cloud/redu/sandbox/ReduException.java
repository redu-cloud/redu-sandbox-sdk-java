package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Every refusal or failure of a redu call. Branch on {@link #code()}: it is redu's stable code (sandbox_not_found,
 * quota_exceeded, ...) or one of the client's own ({@link #NETWORK_ERROR}, {@link #CANCELED}, {@link #WAIT_TIMEOUT},
 * {@link #STILL_PENDING}, {@link #UNEXPECTED_ANSWER}). {@link #reduMessage()} and {@link #hint()} are redu's own
 * sentences, for a person or an agent to read.
 *
 * <p>redu answers every /v1 error as {@code {"error": {"code", "message", "hint"?}}}. A few answers come from in
 * front of that envelope and are not JSON (a refused session token is a plain-text 403 "Access denied" from the auth
 * layer, a proxy's 502 or 504 is an HTML page): those get a code from their status ({@link #codeForStatus}).
 *
 * <p>Neither {@link #getMessage()} nor {@link #toString()} ever holds a terminal's password or a session's token: the
 * answers of the terminal and SSH session routes are never copied into {@link #details()}. No error of this client
 * holds a secret's value or registry credentials either.
 */
public final class ReduException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** No HTTP answer at all: the connection failed, or the request was cut at the request timeout. Status 0. */
    public static final String NETWORK_ERROR = "network_error";
    /** The calling thread was interrupted before the call finished. Status 0; the cause is the interruption. */
    public static final String CANCELED = "canceled";
    /**
     * A create, a delete, a public name's change, a terminal's open or close, an extend, a state change, a snapshot's
     * take or delete, a fork, a resize, a change of egress rules, a lifecycle change, a template build's start or a
     * template's delete, or a change of secrets or of SSH keys was still running when the client stopped waiting for it
     * (its {@link #workflowId()} says where to read it later), or a followed command was still running at the follow's
     * timeout.
     */
    public static final String WAIT_TIMEOUT = "wait_timeout";
    /**
     * A read kept answering "pending" after every retry, a command had no result after every attempt, or a session
     * through the platform ({@link Sandboxes#openSsh}, a terminal over the websocket) was not ready after
     * {@link Sandboxes#SESSION_OPEN_ATTEMPTS} requests (status 202: open it again in a moment).
     */
    public static final String STILL_PENDING = "still_pending";
    /** redu answered 2xx with a body this client does not recognise. */
    public static final String UNEXPECTED_ANSWER = "unexpected_answer";

    /** What redu's error envelope calls a bare status (its STATUS_CODE_NAMES), for an answer with no envelope. */
    public static final Map<Integer, String> STATUS_CODE_NAMES = Map.ofEntries(
            Map.entry(400, "bad_request"),
            Map.entry(401, "unauthorized"),
            Map.entry(402, "payment_required"),
            Map.entry(403, "forbidden"),
            Map.entry(404, "not_found"),
            Map.entry(405, "method_not_allowed"),
            Map.entry(409, "conflict"),
            Map.entry(413, "payload_too_large"),
            Map.entry(422, "validation_error"),
            Map.entry(429, "rate_limited"),
            Map.entry(500, "internal_error"),
            Map.entry(502, "bad_gateway"),
            Map.entry(503, "service_unavailable"),
            Map.entry(504, "gateway_timeout"));

    /** The code of an answer with this status and no envelope: {@link #STATUS_CODE_NAMES}, else "error". */
    public static String codeForStatus(int status) {
        return STATUS_CODE_NAMES.getOrDefault(status, "error");
    }

    private final int status;
    private final String code;
    private final String reduMessage;
    private final String hint;
    private final transient JsonNode details;
    private final Duration retryAfter;
    private final String workflowId;
    private final Ran ran;
    private final String idempotencyKey;
    private final String method;
    private final String path;

    private ReduException(Builder b) {
        super(format(b.status, b.code, b.message), b.cause);
        this.status = b.status;
        this.code = b.code;
        this.reduMessage = b.message == null ? "" : b.message;
        this.hint = b.hint == null ? "" : b.hint;
        this.details = b.details;
        this.retryAfter = b.retryAfter;
        this.workflowId = b.workflowId == null ? "" : b.workflowId;
        this.ran = b.ran;
        this.idempotencyKey = b.idempotencyKey == null ? "" : b.idempotencyKey;
        this.method = b.method == null ? "" : b.method;
        this.path = b.path == null ? "" : b.path;
    }

    private static String format(int status, String code, String message) {
        if (status == 0) {
            return "redu: " + message + " (" + code + ")";
        }
        return "redu: " + message + " (" + code + ", HTTP " + status + ")";
    }

    /** The HTTP status, or 0 when no answer came back. */
    public int status() {
        return status;
    }

    /** redu's stable code, or one of the client's own. */
    public String code() {
        return code;
    }

    /** redu's sentence, unchanged ({@link #getMessage()} adds the code and the status). */
    public String reduMessage() {
        return reduMessage;
    }

    /** redu's hint, unchanged; empty when it gave none. */
    public String hint() {
        return hint;
    }

    /**
     * The rest of redu's error object: a validation error's issues, a scope error's required_scope and
     * granted_scopes, a followed command's offsets. Null when there is none.
     */
    public JsonNode details() {
        return details;
    }

    /** The answer's Retry-After, when it had one. */
    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }

    /** Set when the error is how a request that answered 202 ended, or a wait for one; else empty. */
    public String workflowId() {
        return workflowId;
    }

    /** On errors of exec and startCommand: whether running the command again is safe. Null on every other error. */
    public Ran ran() {
        return ran;
    }

    /** On errors of exec and startCommand: the Idempotency-Key the command was tried under. */
    public String idempotencyKey() {
        return idempotencyKey;
    }

    /** The request's method. */
    public String method() {
        return method;
    }

    /** The request's path (with its query). */
    public String path() {
        return path;
    }

    /** Whether this error has this code. */
    public boolean is(String code) {
        return this.code.equals(code);
    }

    Builder toBuilder() {
        Builder b = new Builder(status, code, reduMessage);
        b.hint = hint;
        b.details = details;
        b.retryAfter = retryAfter;
        b.workflowId = workflowId;
        b.ran = ran;
        b.idempotencyKey = idempotencyKey;
        b.method = method;
        b.path = path;
        b.cause = getCause();
        return b;
    }

    ReduException withRan(Ran ran, String key) {
        Builder b = toBuilder();
        b.ran = ran;
        b.idempotencyKey = key;
        return b.build();
    }

    ReduException withWorkflowId(String workflowId) {
        Builder b = toBuilder();
        b.workflowId = workflowId;
        return b.build();
    }

    static Builder builder(int status, String code, String message) {
        return new Builder(status, code, message);
    }

    static final class Builder {
        final int status;
        final String code;
        final String message;
        String hint;
        JsonNode details;
        Duration retryAfter;
        String workflowId;
        Ran ran;
        String idempotencyKey;
        String method;
        String path;
        Throwable cause;

        Builder(int status, String code, String message) {
            this.status = status;
            this.code = code;
            this.message = message;
        }

        Builder hint(String v) {
            hint = v;
            return this;
        }

        Builder details(JsonNode v) {
            details = v;
            return this;
        }

        Builder retryAfter(Duration v) {
            retryAfter = v;
            return this;
        }

        Builder workflowId(String v) {
            workflowId = v;
            return this;
        }

        Builder ran(Ran v) {
            ran = v;
            return this;
        }

        Builder idempotencyKey(String v) {
            idempotencyKey = v;
            return this;
        }

        Builder request(String m, String p) {
            method = m;
            path = p;
            return this;
        }

        Builder cause(Throwable v) {
            cause = v;
            return this;
        }

        ReduException build() {
            return new ReduException(this);
        }
    }
}

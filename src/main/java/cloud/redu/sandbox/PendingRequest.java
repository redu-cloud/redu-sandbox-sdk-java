package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The 202 of a request with no answer within redu's wait (about 40 s). Its workflowId is read with
 * {@link Sandboxes#getRequest} or {@link Sandboxes#waitForRequest}.
 *
 * <p>kind, username, password and note are set only on a web terminal's open ({@link Sandboxes#startOpenTerminal}):
 * the password is answered once, here, and never again. {@link #toString()} never shows it. A terminal's open over the
 * platform's websocket answers a plain 202 (no password): its workflowId is not read at /v1/sandboxes/requests, and
 * the terminal is opened again instead.
 *
 * @param kind "web" on a web terminal's open; null otherwise
 */
public record PendingRequest(
        @JsonProperty("status") String status,
        @JsonProperty("workflow_id") String workflowId,
        @JsonProperty("message") String message,
        @JsonProperty("username") String username,
        @JsonProperty("password") String password,
        @JsonProperty("note") String note,
        @JsonProperty("kind") String kind) {

    @Override
    public String toString() {
        return "PendingRequest[status=" + status + ", workflowId=" + workflowId + ", message=" + message
                + ", username=" + username + ", password=" + (password == null ? "null" : "<redacted>") + "]";
    }
}

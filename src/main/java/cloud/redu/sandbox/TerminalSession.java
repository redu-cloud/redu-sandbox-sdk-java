package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * A root shell in a sandbox over the platform's websocket ({@link Sandboxes#openTerminal}): any live sandbox, private
 * ones included. Open url within 60 seconds, once, with a websocket client of your own, offering subprotocols (or with
 * token as a bearer token); binary messages are the terminal's input and output. The token is answered once:
 * {@link #toString()} never shows it, nor the subprotocols that carry it.
 *
 * @param id the sandbox's id
 * @param subprotocols the websocket subprotocols to offer: the protocol, and one that carries the token
 * @param idleTimeoutS seconds with no byte either way before it closes
 */
public record TerminalSession(
        @JsonProperty("id") String id,
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("url") String url,
        @JsonProperty("token") String token,
        @JsonProperty("protocol") String protocol,
        @JsonProperty("subprotocols") List<String> subprotocols,
        @JsonProperty("expires_at") String expiresAt,
        @JsonProperty("idle_timeout_s") int idleTimeoutS,
        @JsonProperty("note") String note) implements OpenedTerminal {

    public TerminalSession {
        subprotocols = subprotocols == null ? List.of() : List.copyOf(subprotocols);
    }

    /** {@link OpenedTerminal#KIND_WEBSOCKET}. */
    @Override
    public String kind() {
        return KIND_WEBSOCKET;
    }

    @Override
    public String toString() {
        return "TerminalSession[id=" + id + ", sessionId=" + sessionId + ", url=" + url + ", token="
                + (token == null ? "null" : "<redacted>") + ", protocol=" + protocol + ", expiresAt=" + expiresAt
                + ", idleTimeoutS=" + idleTimeoutS + "]";
    }
}

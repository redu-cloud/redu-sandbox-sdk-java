package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * POST /v1/sandboxes/{id}/ssh ({@link Sandboxes#openSsh}): ONE SSH connection to the sandbox through the platform's
 * websocket. Open url within 60 seconds, once, with token as a bearer token or offering subprotocols, or run ssh, a
 * ready command for this one connection (it needs websocat). The sandbox's SSH server still asks for one of its keys.
 * The token is answered once: {@link #toString()} never shows it, nor the subprotocols and the command that carry it.
 *
 * @param id the sandbox's id
 * @param kind "websocket"
 * @param subprotocols the websocket subprotocols to offer: the protocol, and one that carries the token
 * @param idleTimeoutS seconds with no byte either way before it closes
 * @param knownHosts the known_hosts lines that pin the sandbox's host keys
 * @param ssh a ready ssh command for this one connection; it holds the token
 */
public record SshSession(
        @JsonProperty("id") String id,
        @JsonProperty("kind") String kind,
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("url") String url,
        @JsonProperty("token") String token,
        @JsonProperty("protocol") String protocol,
        @JsonProperty("subprotocols") List<String> subprotocols,
        @JsonProperty("expires_at") String expiresAt,
        @JsonProperty("idle_timeout_s") int idleTimeoutS,
        @JsonProperty("user") String user,
        @JsonProperty("host_key_alias") String hostKeyAlias,
        @JsonProperty("known_hosts") List<String> knownHosts,
        @JsonProperty("ssh") String ssh,
        @JsonProperty("note") String note) {

    public SshSession {
        subprotocols = subprotocols == null ? List.of() : List.copyOf(subprotocols);
        knownHosts = knownHosts == null ? List.of() : List.copyOf(knownHosts);
    }

    @Override
    public String toString() {
        return "SshSession[id=" + id + ", kind=" + kind + ", sessionId=" + sessionId + ", url=" + url + ", token="
                + (token == null ? "null" : "<redacted>") + ", protocol=" + protocol + ", expiresAt=" + expiresAt
                + ", idleTimeoutS=" + idleTimeoutS + ", user=" + user + ", hostKeyAlias=" + hostKeyAlias + "]";
    }
}

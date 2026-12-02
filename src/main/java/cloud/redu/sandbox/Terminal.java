package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A sandbox's web terminal: a root shell in the browser at url, behind HTTP basic auth with username and password, for
 * a sandbox made with isPublic where the platform offers no terminal over its websocket ({@link OpenedTerminal}'s
 * {@link OpenedTerminal#KIND_WEB}). Anyone with the url and the password has the shell. {@link #toString()} never shows
 * the password.
 *
 * @param dnsId the id of the terminal's public name (port 7681); {@link Sandboxes#closeTerminal} removes it
 * @param password answered once, by the open, and not kept anywhere; to get a new one, open the terminal again (the
 *     old one stops working, the url stays). Null on a terminal read from a request's end
 * @param note redu's sentence about the terminal
 */
public record Terminal(
        @JsonProperty("dns_id") String dnsId,
        @JsonProperty("domain") String domain,
        @JsonProperty("port") int port,
        @JsonProperty("url") String url,
        @JsonProperty("username") String username,
        @JsonProperty("password") String password,
        @JsonProperty("note") String note) implements OpenedTerminal {

    /** The terminal's port in the sandbox, the port its public name forwards to. */
    public static final int PORT = 7681;

    /** {@link OpenedTerminal#KIND_WEB}. */
    @Override
    public String kind() {
        return KIND_WEB;
    }

    /** This terminal with the login a 202 carried: its password, and its username and note when it has none. */
    Terminal withLogin(String password, String username, String note) {
        return new Terminal(dnsId, domain, port, url,
                this.username == null || this.username.isEmpty() ? username : this.username, password,
                this.note == null || this.note.isEmpty() ? note : this.note);
    }

    @Override
    public String toString() {
        return "Terminal[dnsId=" + dnsId + ", domain=" + domain + ", port=" + port + ", url=" + url + ", username="
                + username + ", password=" + (password == null ? "null" : "<redacted>") + "]";
    }
}

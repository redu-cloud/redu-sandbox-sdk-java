package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What DELETE /v1/sandboxes/{id}/terminal found.
 *
 * @param terminal {@link #STOPPED}, {@link #NONE} or {@link #NOT_STOPPED}
 * @param stopped true only when a running terminal was stopped
 * @param dnsId the public name removed, or null when it had none
 * @param platformTerminals what the close did to the terminals opened over the platform's websocket:
 *     {@link #PLATFORM_ENDED} (it ended them, platformTerminalsEnded says how many; a token handed out before no
 *     longer opens one) or {@link #PLATFORM_NOT_CLOSED} (it could not: they end when their connection closes, after
 *     their idle timeout, or when the sandbox is deleted); null from an API from before them
 * @param platformTerminalsEnded how many it ended, on {@link #PLATFORM_ENDED}
 * @param platformTerminalsNote redu's sentence about them
 */
public record TerminalClosed(
        @JsonProperty("id") String id,
        @JsonProperty("terminal") String terminal,
        @JsonProperty("stopped") boolean stopped,
        @JsonProperty("dns_id") String dnsId,
        @JsonProperty("note") String note,
        @JsonProperty("hint") String hint,
        @JsonProperty("platform_terminals") String platformTerminals,
        @JsonProperty("platform_terminals_ended") Integer platformTerminalsEnded,
        @JsonProperty("platform_terminals_note") String platformTerminalsNote) {

    /** A terminal was running and is stopped. */
    public static final String STOPPED = "stopped";
    /** No terminal was running, so none was stopped. */
    public static final String NONE = "none";
    /**
     * The terminal could not be stopped (the sandbox is paused or not running, or the stop failed). Its public name
     * is removed, but it may run again with its old password when the sandbox runs: close it again once it runs, or
     * delete the sandbox.
     */
    public static final String NOT_STOPPED = "not_stopped";

    /** The close ended the terminals opened over the platform's websocket. */
    public static final String PLATFORM_ENDED = "ended";
    /** The close could not end the terminals opened over the platform's websocket. */
    public static final String PLATFORM_NOT_CLOSED = "not_closed";
}

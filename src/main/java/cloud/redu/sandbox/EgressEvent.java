package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * One entry of a sandbox's connection log (GET /v1/sandboxes/{id}/egress/log). Which fields are set depends on
 * {@link #type()}; the others are null.
 *
 * <ul>
 *   <li>{@link #CONNECT}: host, claimedHost, address, requestedAddress, port, protocol;
 *   <li>{@link #DENIED}: connectSeq, rule (the number of the rule that denied it, as a string, or
 *       {@link #RULE_DEFAULT});
 *   <li>{@link #CLOSED}: connectSeq, bytesOut, bytesIn, durationMs;
 *   <li>{@link #FAILED}: connectSeq;
 *   <li>{@link #REFUSED} (before any rule saw it): reason, counts, and address and port when known.
 * </ul>
 *
 * @param seq the log's own counter: {@link EgressLog#nextSince()} is read past it
 * @param at when it happened (ISO 8601 with milliseconds), or null
 * @param host the name the connection carried (TLS or HTTP) when the sandbox's name lookup knows it
 * @param claimedHost a name it carried that the lookup did not know: shown, never matched by a rule
 * @param requestedAddress the address the sandbox asked for, when the name sent it elsewhere
 * @param protocol "tls", "http" or "tcp"
 * @param connectSeq the seq of the connect event this one is about
 * @param reason {@link #TOO_MANY_OPEN}, {@link #TOO_FAST} or {@link #LOCAL_ADDRESS}
 * @param counts how many connections were refused for each reason
 */
public record EgressEvent(
        @JsonProperty("type") String type,
        @JsonProperty("seq") long seq,
        @JsonProperty("at") String at,
        @JsonProperty("host") String host,
        @JsonProperty("claimed_host") String claimedHost,
        @JsonProperty("address") String address,
        @JsonProperty("requested_address") String requestedAddress,
        @JsonProperty("port") Integer port,
        @JsonProperty("protocol") String protocol,
        @JsonProperty("connect_seq") Long connectSeq,
        @JsonProperty("rule") String rule,
        @JsonProperty("bytes_out") Long bytesOut,
        @JsonProperty("bytes_in") Long bytesIn,
        @JsonProperty("duration_ms") Double durationMs,
        @JsonProperty("reason") String reason,
        @JsonProperty("counts") Map<String, Long> counts) {

    /** The sandbox opened a connection. */
    public static final String CONNECT = "connect";
    /** A rule (or the default action) refused it. */
    public static final String DENIED = "denied";
    /** It closed, with the bytes it moved. */
    public static final String CLOSED = "closed";
    /** It failed. */
    public static final String FAILED = "failed";
    /** It was refused before any rule saw it. */
    public static final String REFUSED = "refused";

    /** {@link #rule()} when the default action denied it. */
    public static final String RULE_DEFAULT = "default";

    /** Too many connections were open at once. */
    public static final String TOO_MANY_OPEN = "too_many_open";
    /** Connections were opened too fast. */
    public static final String TOO_FAST = "too_fast";
    /** A local address, which a sandbox can never reach. */
    public static final String LOCAL_ADDRESS = "local_address";

    public EgressEvent {
        counts = counts == null ? null : Map.copyOf(counts);
    }
}

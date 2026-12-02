package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The answer of {@link Sandboxes#changeEgress}: the sandbox's id, its egress rules now (as every read shows them from
 * then on), and how many of its open connections the new rules closed.
 *
 * @param egress its rules now
 * @param connectionsClosed how many of its open connections the new rules closed; null when the sandbox service did
 *     not say
 */
public record EgressChange(
        @JsonProperty("id") String id,
        @JsonProperty("egress") SandboxEgress egress,
        @JsonProperty("connections_closed") Integer connectionsClosed) {
}

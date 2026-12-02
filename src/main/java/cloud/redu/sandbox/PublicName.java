package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A public https name of a sandbox: its id (for {@link Sandboxes#removePublicName}), the name, the port in the
 * sandbox it reaches, and its url.
 */
public record PublicName(
        @JsonProperty("id") String id,
        @JsonProperty("domain") String domain,
        @JsonProperty("port") int port,
        @JsonProperty("url") String url) {
}

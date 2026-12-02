package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * A secret as redu shows it: its name and the hosts it is sent to, never its value.
 *
 * @param hosts the host names, as redu keeps them (lower case, no trailing dot)
 */
public record SecretView(@JsonProperty("name") String name, @JsonProperty("hosts") List<String> hosts) {
    public SecretView {
        hosts = hosts == null ? List.of() : List.copyOf(hosts);
    }
}

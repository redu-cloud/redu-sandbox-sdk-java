package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * One page of a sandbox's connection log. Ask again from nextSince for what comes after it.
 *
 * @param events the connection events after the since asked for, oldest first; can be empty while more is true (the
 *     records read were not connections)
 * @param nextSince where the next read starts: the last record read, so nothing is skipped or seen twice
 * @param more whether the log may go on past nextSince
 */
public record EgressLog(
        @JsonProperty("events") List<EgressEvent> events,
        @JsonProperty("next_since") long nextSince,
        @JsonProperty("more") boolean more) {

    public EgressLog {
        events = events == null ? List.of() : List.copyOf(events);
    }
}

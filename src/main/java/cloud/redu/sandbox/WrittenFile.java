package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/** The answer of {@link Sandboxes#writeFile}: the path and how many bytes were written. */
public record WrittenFile(@JsonProperty("path") String path, @JsonProperty("bytes") long bytes) {
}

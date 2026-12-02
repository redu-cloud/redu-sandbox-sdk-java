package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * The answer of {@link Sandboxes#setSecrets} and {@link Sandboxes#removeSecrets}: the secrets the sandbox has now,
 * names and hosts only.
 */
public record SandboxSecrets(@JsonProperty("id") String id, @JsonProperty("secrets") List<SecretView> secrets) {
    public SandboxSecrets {
        secrets = secrets == null ? List.of() : List.copyOf(secrets);
    }
}

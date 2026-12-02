package cloud.redu.sandbox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One secret bound to hosts, for a create ({@link CreateSandboxInput#secrets}) or {@link Sandboxes#setSecrets}: the
 * sandbox sees a placeholder in the env variable name, and the platform puts the real value into requests to those
 * hosts only, so code in the sandbox never reads it. redu checks the rules; {@link #toString()} never shows the value,
 * and no error of this client ever carries it.
 *
 * <p>A value is never shown back: every read and answer lists names and hosts only. It lives in the sandbox's own
 * memory; to keep the sandbox through the platform's maintenance (an update or a planned restart) it is written into
 * the sandbox's saved state on the server it runs on, readable by the platform only, and removed when the sandbox is
 * brought back.
 *
 * @param name the env variable it is placed in: capitals, digits and _, not starting with a digit, at most 64
 * @param value 1 to 8192 printable ASCII characters
 * @param hosts 1 to 16 host names it may be sent to, such as api.anthropic.com: no wildcards, no addresses
 */
public record SecretInput(String name, String value, List<String> hosts) {
    public SecretInput {
        hosts = hosts == null ? null : Collections.unmodifiableList(new ArrayList<>(hosts));
    }

    /** A secret of this name and value, sent to these hosts only. */
    public static SecretInput of(String name, String value, String... hosts) {
        return new SecretInput(name, value, hosts == null ? null : Arrays.asList(hosts));
    }

    @Override
    public String toString() {
        return "SecretInput[name=" + name + ", value=" + (value == null ? "null" : "<redacted>") + ", hosts=" + hosts
                + "]";
    }
}

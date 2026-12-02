package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * What a sandbox may connect out to, as every read of it answers: its rules, the default action, and when they were
 * set. A sandbox created without rules reads as {@code allow}, no rules, updatedAt null.
 *
 * @param defaultAction {@link EgressRule#ALLOW} or {@link EgressRule#DENY}: what happens to a connection no rule
 *     matches
 * @param rules tried in order; the first that matches decides
 * @param updatedAt when the rules were set (ISO 8601), or null when the sandbox has had none
 */
public record SandboxEgress(
        @JsonProperty("default_action") String defaultAction,
        @JsonProperty("rules") List<EgressRule> rules,
        @JsonProperty("updated_at") String updatedAt) {

    public SandboxEgress {
        rules = rules == null ? List.of() : List.copyOf(rules);
    }

    /** Whether everything is allowed: no rule, and the default allows. */
    public boolean allowsAll() {
        return EgressRule.ALLOW.equals(defaultAction) && rules.isEmpty();
    }
}

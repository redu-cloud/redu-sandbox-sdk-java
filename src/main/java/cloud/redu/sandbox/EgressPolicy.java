package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What a sandbox may connect out to (TCP), set at its create ({@link CreateSandboxInput#egress}): its rules, tried in
 * order, the first that matches deciding, and the default action for a connection no rule matches. A create without
 * one allows everything. A fork keeps its original's rules.
 *
 * <pre>{@code
 * EgressPolicy.denyByDefault()
 *         .rule(EgressRule.allowHosts("pypi.org", "*.pythonhosted.org").onPorts(443))
 *         .rule(EgressRule.allowCidrs("198.51.100.0/24"))
 * }</pre>
 */
public final class EgressPolicy {
    private final String defaultAction;
    private final List<EgressRule> rules = new ArrayList<>();

    private EgressPolicy(String defaultAction) {
        this.defaultAction = defaultAction;
    }

    /** A policy whose default allows: a connection no rule matches goes through. */
    public static EgressPolicy allowByDefault() {
        return new EgressPolicy(EgressRule.ALLOW);
    }

    /** A policy whose default denies: only what a rule allows goes through. */
    public static EgressPolicy denyByDefault() {
        return new EgressPolicy(EgressRule.DENY);
    }

    /** The rules a sandbox has ({@link Sandbox#egress()}), to give another sandbox the same ones. */
    public static EgressPolicy of(SandboxEgress view) {
        Objects.requireNonNull(view, "redu: EgressPolicy.of needs a sandbox's egress");
        EgressPolicy p = new EgressPolicy(view.defaultAction());
        view.rules().forEach(p::rule);
        return p;
    }

    /** Adds a rule after the ones added before it. */
    public EgressPolicy rule(EgressRule r) {
        rules.add(Objects.requireNonNull(r, "redu: a rule cannot be null"));
        return this;
    }

    /** {@link EgressRule#ALLOW} or {@link EgressRule#DENY}: what happens to a connection no rule matches. */
    public String defaultAction() {
        return defaultAction;
    }

    /** The rules, in the order they are tried. */
    public List<EgressRule> rules() {
        return List.copyOf(rules);
    }

    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.put("default_action", defaultAction);
        ArrayNode a = o.putArray("rules");
        rules.forEach(r -> a.add(r.toJson()));
        return o;
    }
}

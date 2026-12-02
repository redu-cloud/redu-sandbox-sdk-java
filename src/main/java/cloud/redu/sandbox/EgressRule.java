package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One egress rule: an action, and what it matches. A rule written for {@link EgressPolicy} and a rule read back in
 * {@link SandboxEgress#rules()} are this same type, so a sandbox's rules can be given to another sandbox as they are.
 *
 * <p>A rule matches host names or address ranges (not both: write two rules), either of them with ports or not, or
 * ports alone. redu normalizes what it stores (lowercase names, canonical networks), and checks every limit: at most
 * 32 rules, 256 host names and 128 address ranges in all, and 32 port entries per rule.
 *
 * <pre>{@code
 * EgressRule.allowHosts("pypi.org", "*.pythonhosted.org").onPorts(443)
 * EgressRule.allowCidrs("198.51.100.0/24").onPortRange(8000, 8999)
 * EgressRule.denyPorts(25)
 * }</pre>
 *
 * @param action {@link #ALLOW} or {@link #DENY}
 * @param hosts exact names ("pypi.org"), or "*.example.com" for every name under it (not example.com itself),
 *     matched against the name a TLS or HTTP connection carries; empty when the rule has none
 * @param cidrs IPv4 networks ("198.51.100.0/24"; a bare address is a /32); empty when the rule has none
 * @param ports TCP ports, each "443" or a range "8000-8999"; empty when the rule matches every port
 */
public record EgressRule(
        @JsonProperty("action") String action,
        @JsonProperty("hosts") List<String> hosts,
        @JsonProperty("cidrs") List<String> cidrs,
        @JsonProperty("ports") List<String> ports) {

    /** The rule lets a connection it matches through. */
    public static final String ALLOW = "allow";
    /** The rule refuses a connection it matches. */
    public static final String DENY = "deny";

    private static final Pattern ONE_PORT = Pattern.compile("^\\d{1,5}$");

    public EgressRule {
        hosts = hosts == null ? List.of() : List.copyOf(hosts);
        cidrs = cidrs == null ? List.of() : List.copyOf(cidrs);
        ports = ports == null ? List.of() : List.copyOf(ports);
    }

    /** Allows connections to these host names. */
    public static EgressRule allowHosts(String... hosts) {
        return new EgressRule(ALLOW, List.of(hosts), null, null);
    }

    /** Refuses connections to these host names. */
    public static EgressRule denyHosts(String... hosts) {
        return new EgressRule(DENY, List.of(hosts), null, null);
    }

    /** Allows connections to these IPv4 networks or addresses. */
    public static EgressRule allowCidrs(String... cidrs) {
        return new EgressRule(ALLOW, null, List.of(cidrs), null);
    }

    /** Refuses connections to these IPv4 networks or addresses. */
    public static EgressRule denyCidrs(String... cidrs) {
        return new EgressRule(DENY, null, List.of(cidrs), null);
    }

    /** Allows connections to these ports, whatever their destination. */
    public static EgressRule allowPorts(int... ports) {
        return new EgressRule(ALLOW, null, null, null).onPorts(ports);
    }

    /** Refuses connections to these ports, whatever their destination. */
    public static EgressRule denyPorts(int... ports) {
        return new EgressRule(DENY, null, null, null).onPorts(ports);
    }

    /** This rule, matching only these ports too (added to the ports it has). */
    public EgressRule onPorts(int... more) {
        List<String> p = new ArrayList<>(ports);
        for (int x : more) {
            p.add(String.valueOf(x));
        }
        return new EgressRule(action, hosts, cidrs, p);
    }

    /** This rule, matching the ports from to to too, both included (added to the ports it has). */
    public EgressRule onPortRange(int from, int to) {
        List<String> p = new ArrayList<>(ports);
        p.add(from + "-" + to);
        return new EgressRule(action, hosts, cidrs, p);
    }

    /** The rule as POST /v1/sandboxes takes it: a port is a number, a range a string. Empty lists are left out. */
    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.put("action", action);
        if (!hosts.isEmpty()) {
            ArrayNode a = o.putArray("hosts");
            hosts.forEach(a::add);
        }
        if (!cidrs.isEmpty()) {
            ArrayNode a = o.putArray("cidrs");
            cidrs.forEach(a::add);
        }
        if (!ports.isEmpty()) {
            ArrayNode a = o.putArray("ports");
            for (String p : ports) {
                if (p != null && ONE_PORT.matcher(p).matches()) {
                    a.add(Integer.parseInt(p));
                } else {
                    a.add(p);
                }
            }
        }
        return o;
    }
}

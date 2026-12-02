package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The body of POST /v1/sandboxes/{id}/fork. Every field is optional: a fork takes its template, size and placement
 * from its original, and is public when the original is. The schema is strict, and a field left unset is left out.
 *
 * <pre>{@code
 * new ForkInput().name("try-2").timeoutS(600)
 * }</pre>
 */
public final class ForkInput {
    private String name;
    private Integer timeoutS;
    private Map<String, String> env;
    private Double maxSpend;
    private Integer idlePauseS;

    /** A fork with every default: an hour, no name, no environment, no spend cap of its own. */
    public ForkInput() {
    }

    /** 1 to 255 printable characters. */
    public ForkInput name(String name) {
        this.name = name;
        return this;
    }

    /**
     * How long the copy lives, in seconds: 60 or more, up to the account's longest life
     * ({@link SandboxLimits#maxLifetimeS()}), 3600 when left out. A copy never starts with no end: extend it with
     * {@link Sandboxes#NO_END} once it runs. redu checks the bounds (400 validation_error).
     */
    public ForkInput timeoutS(int seconds) {
        this.timeoutS = seconds;
        return this;
    }

    /**
     * The environment of the copy's commands: they get only these (the original's environment is not copied). Up to
     * 64 variables, 32 KiB in all.
     */
    public ForkInput env(Map<String, String> env) {
        this.env = env == null ? null : new LinkedHashMap<>(env);
        return this;
    }

    /** The copy's own spend cap in GBP (0.10 to 1000): the original's cap is not copied. */
    public ForkInput maxSpend(double gbp) {
        this.maxSpend = gbp;
        return this;
    }

    /**
     * The copy's own idle pause: 0 to 86400 seconds without activity before it is paused by itself (0 never pauses
     * it). Unset, the copy keeps the original's.
     */
    public ForkInput idlePauseS(int seconds) {
        this.idlePauseS = seconds;
        return this;
    }

    /** The body, or null when no field is set (the route takes no body as every default). */
    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (name != null && !name.isEmpty()) {
            o.put("name", name);
        }
        if (timeoutS != null) {
            o.put("timeout_s", timeoutS);
        }
        if (env != null && !env.isEmpty()) {
            ObjectNode e = o.putObject("env");
            env.forEach(e::put);
        }
        if (maxSpend != null) {
            o.put("max_spend", maxSpend);
        }
        if (idlePauseS != null) {
            o.put("idle_pause_s", idlePauseS);
        }
        return o.isEmpty() ? null : o;
    }
}

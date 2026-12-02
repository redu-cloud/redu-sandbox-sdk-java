package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The body of PUT /v1/sandboxes/{id}/lifecycle ({@link Sandboxes#setLifecycle}): at least one field. A field left
 * unset stays as it is, and is left out of the body (the schema is strict). redu checks the bounds.
 *
 * <pre>{@code
 * new LifecycleInput().idlePauseS(300).maxSpend(5.0).timeoutS(7200)
 * new LifecycleInput().removeMaxSpend()
 * }</pre>
 */
public final class LifecycleInput {
    private Integer timeoutS;
    private Double maxSpend;
    private boolean removeMaxSpend;
    private Integer idlePauseS;

    /** Nothing set yet: set timeoutS, maxSpend (or removeMaxSpend) or idlePauseS. */
    public LifecycleInput() {
    }

    /**
     * It then lives this many seconds from now (60 or more, up to the account's longest life,
     * {@link SandboxLimits#maxLifetimeS()}), as extend does: never less than it already would (a sandbox with no end
     * keeps it), and never past the account's longest life. Never 0: no end is given by {@link Sandboxes#extend} only
     * (redu answers 0 here 400 validation_error).
     */
    public LifecycleInput timeoutS(int seconds) {
        this.timeoutS = seconds;
        return this;
    }

    /** A new spend cap in GBP (0.10 to 1000), above what it has cost so far. It replaces an earlier removeMaxSpend. */
    public LifecycleInput maxSpend(double gbp) {
        this.maxSpend = gbp;
        this.removeMaxSpend = false;
        return this;
    }

    /** Removes its spend cap (sent as "max_spend": null). It replaces an earlier maxSpend. */
    public LifecycleInput removeMaxSpend() {
        this.maxSpend = null;
        this.removeMaxSpend = true;
        return this;
    }

    /**
     * A new idle pause: 0 to 86400 seconds without activity before it is paused by itself. 0 never pauses it, and
     * wakes a sandbox that is asleep for idleness.
     */
    public LifecycleInput idlePauseS(int seconds) {
        this.idlePauseS = seconds;
        return this;
    }

    ObjectNode toJson() {
        if (timeoutS == null && maxSpend == null && !removeMaxSpend && idlePauseS == null) {
            throw new IllegalArgumentException(
                    "redu: a lifecycle change needs timeoutS, maxSpend, removeMaxSpend or idlePauseS");
        }
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (timeoutS != null) {
            o.put("timeout_s", timeoutS);
        }
        if (removeMaxSpend) {
            o.putNull("max_spend");
        } else if (maxSpend != null) {
            o.put("max_spend", maxSpend);
        }
        if (idlePauseS != null) {
            o.put("idle_pause_s", idlePauseS);
        }
        return o;
    }
}

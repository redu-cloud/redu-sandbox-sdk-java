package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * What a lifecycle change did ({@link LifecycleChanged#changed()}), each part only when it changed it (null
 * otherwise). A change that failed after its idle pause or its cap was applied says so in the error:
 * {@link #appliedOf(ReduException)} reads it.
 *
 * @param idlePauseS its idle pause, from and to
 * @param maxSpend its spend cap, from and to (null: no cap)
 * @param expiresAt its end, from and to, as an extend changes it (never to no end: {@link Sandboxes#extend} with
 *     {@link Sandboxes#NO_END} does that)
 */
public record LifecycleChanges(
        @JsonProperty("idle_pause_s") IdlePause idlePauseS,
        @JsonProperty("max_spend") MaxSpend maxSpend,
        @JsonProperty("expires_at") ExpiresAt expiresAt) {

    /**
     * A change of the idle pause.
     *
     * @param from the idle pause before, or null when none was set
     * @param to the idle pause now (0 never pauses it)
     */
    public record IdlePause(@JsonProperty("from") Integer from, @JsonProperty("to") int to) {
    }

    /**
     * A change of the spend cap, in GBP.
     *
     * @param from the cap before, or null when it had none
     * @param to the cap now, or null when it was removed
     */
    public record MaxSpend(@JsonProperty("from") Double from, @JsonProperty("to") Double to) {
    }

    /**
     * A change of the sandbox's end, by the extend's own rule.
     *
     * @param from its end before; null when it had no end
     * @param to its end now; null when it has no end (a sandbox with no end keeps it)
     * @param capped true when the account's longest life cut the ask
     * @param extended false when it already lived longer, or had no end (its end did not move)
     */
    public record ExpiresAt(
            @JsonProperty("from") String from,
            @JsonProperty("to") String to,
            @JsonProperty("capped") boolean capped,
            @JsonProperty("extended") boolean extended) {
    }

    /**
     * What a lifecycle change that failed had applied before a later step failed (the error's "applied": its idle
     * pause, its cap, or both), or null when the error says nothing was.
     */
    public static LifecycleChanges appliedOf(ReduException e) {
        if (e == null || e.details() == null) {
            return null;
        }
        JsonNode a = e.details().get("applied");
        if (a == null || !a.isObject()) {
            return null;
        }
        LifecycleChanges c = Json.decode(a, LifecycleChanges.class);
        if (c == null || (c.idlePauseS() == null && c.maxSpend() == null)) {
            return null;
        }
        return c;
    }
}

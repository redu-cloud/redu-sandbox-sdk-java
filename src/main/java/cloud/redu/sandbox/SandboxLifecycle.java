package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * GET /v1/sandboxes/{id}/lifecycle: what puts a sandbox to sleep and what ends it, in one place ({@link
 * Sandboxes#getLifecycle}). Times are ISO 8601 strings; money is in GBP.
 *
 * @param idlePauseS seconds without activity before it is paused by itself, or null when none was set; 0 never pauses
 *     it
 * @param idlePauseChangeable whether {@link Sandboxes#setLifecycle} can change its idle pause on this platform now
 * @param expiresAt when it is deleted by itself, unless it is extended; null for a sandbox with no end
 * @param maxExpiresAt the latest it can live, however often it is extended ({@link Sandbox#maxExpiresAt()}); null
 *     when there is none: it has no end, or the platform has no longest life
 * @param spend what it has cost so far
 * @param maxSpend its own spend cap, or null when it has none
 * @param keySpendCap the monthly cap of the API key that made it, or null when it has none
 */
public record SandboxLifecycle(
        @JsonProperty("id") String id,
        @JsonProperty("status") String status,
        @JsonProperty("idle_pause_s") Integer idlePauseS,
        @JsonProperty("idle_pause_changeable") boolean idlePauseChangeable,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("expires_at") String expiresAt,
        @JsonProperty("max_expires_at") String maxExpiresAt,
        @JsonProperty("spend") double spend,
        @JsonProperty("max_spend") Double maxSpend,
        @JsonProperty("spend_updated_at") String spendUpdatedAt,
        @JsonProperty("key_spend_cap") KeySpendCap keySpendCap) {

    /**
     * An API key's monthly sandbox spend cap and what its sandboxes and snapshots have cost this month, in GBP.
     *
     * @param cap the key's monthly cap
     * @param spent what it has cost this month
     */
    public record KeySpendCap(@JsonProperty("cap") double cap, @JsonProperty("spent") double spent) {
    }
}

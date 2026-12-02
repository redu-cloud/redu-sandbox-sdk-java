package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A sandbox that ended in the last 7 days, from redu's own record ({@link Sandboxes#listEnded},
 * {@link Sandboxes#getEnded}).
 *
 * @param status "ended"
 * @param endReason {@link #DELETED}, {@link #EXPIRED}, {@link #MAX_SPEND}, {@link #KEY_SPEND_CAP}, {@link #LOST},
 *     another value redu adds later, or null when no reason was recorded
 * @param spend what it cost in all, in GBP
 * @param maxSpend its own spend cap, or null when it had none
 * @param readableUntil until when it can be read here: 7 days after it ended
 * @param fromSnapshot the snapshot it was created from, or null
 * @param forkedFrom the sandbox it was a copy of, or null
 * @param networkId the private network it was on, or null
 */
public record EndedSandbox(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("template") String template,
        @JsonProperty("status") String status,
        @JsonProperty("vcpus") Integer vcpus,
        @JsonProperty("memory_mb") Integer memoryMb,
        @JsonProperty("disk_gb") Integer diskGb,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("ended_at") String endedAt,
        @JsonProperty("end_reason") String endReason,
        @JsonProperty("spend") double spend,
        @JsonProperty("max_spend") Double maxSpend,
        @JsonProperty("readable_until") String readableUntil,
        @JsonProperty("from_snapshot") String fromSnapshot,
        @JsonProperty("forked_from") String forkedFrom,
        @JsonProperty("network_id") String networkId) {

    /** It was deleted. */
    public static final String DELETED = "deleted";
    /** Its timeout ran out. */
    public static final String EXPIRED = "expired";
    /** It reached its own spend cap. */
    public static final String MAX_SPEND = "max_spend";
    /** The API key that made it reached its monthly spend cap. */
    public static final String KEY_SPEND_CAP = "key_spend_cap";
    /** A sandbox with no end that a failure of the server it ran on ended; the platform deleted it. */
    public static final String LOST = "lost";
}

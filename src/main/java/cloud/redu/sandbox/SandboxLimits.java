package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * GET /v1/sandboxes/limits: the account's sandbox limits, what counts against them now and what is left
 * ({@link Sandboxes#limits}); from the API of 1 Dec 2026 also how long its sandboxes may live, whether it may ask for a
 * sandbox with no end, and its free sandbox. Those three are null when redu leaves them out (an API from before them).
 *
 * @param limits the account's limits
 * @param used what counts against them now
 * @param available limits less used, never below 0
 * @param byStatus the counted sandboxes by state (starting is a sandbox being made)
 * @param snapshots the account's snapshot limit and how many it holds
 * @param counted what counts against the limits, in redu's words
 * @param raise how to have them raised, in redu's words
 * @param maxLifetimeS the largest lifetime in seconds this account may give a create, a fork, an extend or a lifecycle
 *     change: 2592000 (30 days) for an account with no card, at most 31536000 (365 days); while noEnd is false, also
 *     the longest a sandbox of the account lives after its start, extends included. Null when redu does not say
 * @param noEnd true when this account may ask for a sandbox with no end now ({@link Sandboxes#NO_END} at a create or
 *     an extend): the platform offers it and the account has a card. False otherwise; null when redu does not say.
 *     The create's other billing checks still apply to it
 * @param freeSandbox the account's free sandbox ({@link CreateSandboxInput#free}): whether it can have it now, and
 *     its hours this month; null when redu does not say
 */
public record SandboxLimits(
        @JsonProperty("limits") Counts limits,
        @JsonProperty("used") Counts used,
        @JsonProperty("available") Counts available,
        @JsonProperty("by_status") ByStatus byStatus,
        @JsonProperty("snapshots") SnapshotCounts snapshots,
        @JsonProperty("counted") String counted,
        @JsonProperty("raise") String raise,
        @JsonProperty("max_lifetime_s") Integer maxLifetimeS,
        @JsonProperty("no_end") Boolean noEnd,
        @JsonProperty("free_sandbox") FreeSandbox freeSandbox) {

    /** Sandboxes, vCPUs, memory (MB) and disk (GB). */
    public record Counts(
            @JsonProperty("sandboxes") int sandboxes,
            @JsonProperty("vcpus") int vcpus,
            @JsonProperty("memory_mb") int memoryMb,
            @JsonProperty("disk_gb") int diskGb) {
    }

    /** The counted sandboxes by state. */
    public record ByStatus(
            @JsonProperty("starting") int starting,
            @JsonProperty("running") int running,
            @JsonProperty("paused") int paused,
            @JsonProperty("suspended") int suspended) {
    }

    /** The most snapshots the account can hold, and how many it holds. */
    public record SnapshotCounts(@JsonProperty("limit") int limit, @JsonProperty("used") int used) {
    }

    /**
     * The account's free sandbox: 1 vCPU and 1 GB of memory, never charged, for 50 hours a calendar month (UTC),
     * counted while it runs or is paused (not while it is suspended). It never has no end, and lives at most 30 days
     * after its create, extends included. A field redu leaves out reads null.
     *
     * @param available whether the account can have its free sandbox now; false: reason says why
     * @param reason why it cannot have it now, in redu's words, or null
     * @param size its size: 1 vCPU and 1024 MB
     * @param hoursPerMonth the hours it has each calendar month (50)
     * @param hoursUsed this calendar month's hours used so far, two decimals
     * @param hoursLeft this calendar month's hours left, two decimals
     * @param month the calendar month counted, YYYY-MM (UTC)
     * @param resetsAt when the hours count again: the start of the next calendar month (UTC), ISO 8601
     * @param sandboxId the live free sandbox's id, or null when it has none
     * @param counted what counts toward its hours, in redu's words
     * @param atLimit what happens when the month's hours are used, in redu's words
     * @param maxLifetimeS the longest it lives after its create, extends included, in seconds: 2592000 (30 days),
     *     whatever {@link SandboxLimits#noEnd()} says of the account's other sandboxes
     */
    public record FreeSandbox(
            @JsonProperty("available") Boolean available,
            @JsonProperty("reason") FreeSandboxReason reason,
            @JsonProperty("size") FreeSandboxSize size,
            @JsonProperty("hours_per_month") Integer hoursPerMonth,
            @JsonProperty("hours_used") Double hoursUsed,
            @JsonProperty("hours_left") Double hoursLeft,
            @JsonProperty("month") String month,
            @JsonProperty("resets_at") String resetsAt,
            @JsonProperty("sandbox_id") String sandboxId,
            @JsonProperty("counted") String counted,
            @JsonProperty("at_limit") String atLimit,
            @JsonProperty("max_lifetime_s") Integer maxLifetimeS) {
    }

    /**
     * The free sandbox's size.
     *
     * @param vcpus its vCPUs (1)
     * @param memoryMb its memory in MB (1024)
     */
    public record FreeSandboxSize(@JsonProperty("vcpus") Integer vcpus, @JsonProperty("memory_mb") Integer memoryMb) {
    }

    /**
     * Why an account cannot have its free sandbox now: redu's code, message and hint.
     *
     * @param code redu's code, such as free_sandbox_unavailable, trial_exhausted or account_suspended
     * @param message redu's sentence
     * @param hint what to do, or null
     */
    public record FreeSandboxReason(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message,
            @JsonProperty("hint") String hint) {
    }
}

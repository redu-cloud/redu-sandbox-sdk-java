package cloud.redu.sandbox;

/**
 * redu's codes for the refusals and failures of snapshots, of a create from a snapshot and of a fork, of a create's
 * size, network and volumes, of a resize, of the logs, of a change of egress rules, of a sandbox's lifecycle, of
 * templates built from container images, of secrets bound to hosts, of SSH and the terminals through the platform, of a
 * sandbox with no end, and of the account's free sandbox (the sandbox routes' own answers, with snapshot_in_progress,
 * resize_busy, egress_change_busy, lifecycle_busy, secrets_change_busy and ssh_keys_busy). Compare them with
 * {@link ReduException#is(String)}. Every other code of redu's is a string too: see the "Errors" section of docs/reference.md.
 *
 * <p>A take that ends in {@link #SNAPSHOT_OUTCOME_UNKNOWN} is not one that ends in {@link #SNAPSHOT_NOT_TAKEN}: the
 * first may have left a snapshot, the second promises nothing was kept.
 */
public final class SandboxErrorCodes {
    private SandboxErrorCodes() {
    }

    /** 404: no such snapshot in your account (never one, another account's, or deleted). */
    public static final String SNAPSHOT_NOT_FOUND = "snapshot_not_found";

    /** 409: your account holds the most snapshots it can. Delete one you no longer need, then take this one again. */
    public static final String SNAPSHOT_LIMIT_REACHED = "snapshot_limit_reached";

    /**
     * 409: a command, a background command or a file transfer runs in the sandbox. Take it between them. Nothing was
     * taken.
     */
    public static final String SANDBOX_BUSY_FOR_SNAPSHOT = "sandbox_busy_for_snapshot";

    /**
     * 409: the sandbox is not running or paused (resume a suspended one first), or its template does not take
     * snapshots. Nothing was taken.
     */
    public static final String SNAPSHOT_NOT_POSSIBLE = "snapshot_not_possible";

    /** 409: a snapshot of this sandbox is being taken already (one at a time per sandbox). Wait for it. */
    public static final String SNAPSHOT_IN_PROGRESS = "snapshot_in_progress";

    /**
     * 503: the take's answer was lost and its snapshot was never found: nothing was kept, so taking it again is safe.
     */
    public static final String SNAPSHOT_NOT_TAKEN = "snapshot_not_taken";

    /**
     * 503: the take's answer was lost and could not be confirmed. The snapshot MAY have been taken: then it counts
     * against your account's snapshot limit, possibly without being listed. List the snapshots
     * ({@link Sandboxes#listSnapshots}) and wait a few minutes before taking another.
     */
    public static final String SNAPSHOT_OUTCOME_UNKNOWN = "snapshot_outcome_unknown";

    /** 409: a create from a snapshot that cannot be used now: it is being taken, being deleted, or failed. */
    public static final String SNAPSHOT_UNAVAILABLE = "snapshot_unavailable";

    /**
     * 503: the server that keeps the snapshot cannot start a sandbox from it right now. Nothing was made: try again in
     * a few minutes, or create the sandbox from a template.
     */
    public static final String SNAPSHOT_SERVER_UNAVAILABLE = "snapshot_server_unavailable";

    /** 409: a delete of a snapshot that is still being taken, or that another delete holds. Try again in a minute. */
    public static final String SNAPSHOT_DELETING = "snapshot_deleting";

    /** 409: a command or a file transfer runs in the sandbox: fork it between commands. Nothing was made. */
    public static final String FORK_NOT_NOW = "fork_not_now";

    /** 409: the sandbox's template does not take copies, or no longer takes new sandboxes. Nothing was made. */
    public static final String FORK_UNSUPPORTED = "fork_unsupported";

    /**
     * 503: there is no room for a copy right now: a copy starts on the same server as its sandbox, which is full. Try
     * again in a few minutes, or create a new sandbox.
     */
    public static final String FORK_NO_ROOM = "fork_no_room";

    /** 400: the template cannot be made at that size. Nothing was made. */
    public static final String SIZE_UNSUPPORTED = "size_unsupported";

    /** 404: the create's network_id is not one of your private networks. Nothing was made. */
    public static final String NETWORK_NOT_FOUND = "network_not_found";

    /** 409: that private network has no IPv4 subnet. Nothing was made. */
    public static final String NETWORK_UNUSABLE = "network_unusable";

    /**
     * 409: the sandbox's template cannot be resized (or resizing is switched off), and nothing changed. Its size was
     * set at its create: create a new sandbox at the size you need.
     */
    public static final String RESIZE_NOT_AVAILABLE = "resize_not_available";

    /** 400: outside the range the sandbox's template allows. Nothing changed. */
    public static final String RESIZE_OUT_OF_RANGE = "resize_out_of_range";

    /** 409: not possible right now (no room, or created a moment ago). Nothing changed: try again in a minute. */
    public static final String RESIZE_REFUSED = "resize_refused";

    /** 409: another resize of the sandbox runs; the error's workflowId is that resize. */
    public static final String RESIZE_BUSY = "resize_busy";

    /** 429: the sandbox has changed size the most times one sandbox can. */
    public static final String RESIZE_LIMIT_REACHED = "resize_limit_reached";

    /** 502: the sandbox did not take the new size, and nothing changed. Resizing again is safe. */
    public static final String RESIZE_FAILED = "resize_failed";

    /** 502: resized in part: {@link Sandboxes#get} shows the size it has, which is what it is billed at. */
    public static final String RESIZE_INCOMPLETE = "resize_incomplete";

    /** 502: the resize's answer was lost: {@link Sandboxes#get} shows its size; the same size again is safe. */
    public static final String RESIZE_OUTCOME_UNKNOWN = "resize_outcome_unknown";

    /** 502: the sandbox's log cannot be read past this since: asking again gets the same answer. */
    public static final String EVENT_LOG_UNREADABLE = "event_log_unreadable";

    /**
     * 429: too many of your account's logs are being read at once (at most 2); a read asks again after its
     * Retry-After.
     */
    public static final String TOO_MANY_LOG_READS = "too_many_log_reads";

    /**
     * 409: this platform cannot change a running sandbox's egress rules yet, and nothing changed. The sandbox keeps the
     * rules it was created with: create a sandbox with the rules you need.
     */
    public static final String EGRESS_CHANGE_UNAVAILABLE = "egress_change_unavailable";

    /** 409: the sandbox started before its egress rules could be changed while it runs: it keeps them until it ends. */
    public static final String EGRESS_CHANGE_UNSUPPORTED = "egress_change_unsupported";

    /** 409: another change of the sandbox's egress rules runs; the error's workflowId is that change. */
    public static final String EGRESS_CHANGE_BUSY = "egress_change_busy";

    /**
     * 502: the change's answer was lost and it may have been made: send the same rules again ({@link Sandboxes#get}
     * shows the rules last confirmed until then).
     */
    public static final String EGRESS_CHANGE_OUTCOME_UNKNOWN = "egress_change_outcome_unknown";

    /** 409: the sandbox's outbound connections are not filtered, so egress rules would never apply to it. */
    public static final String EGRESS_NOT_FILTERED = "egress_not_filtered";

    /** 400: the egress rules were refused as written. Nothing changed. */
    public static final String EGRESS_RULES_REFUSED = "egress_rules_refused";

    /** 409: another change of the sandbox (a resize, a suspend or a resume) runs: try again in a moment. */
    public static final String SANDBOX_CHANGING = "sandbox_changing";

    /** 404: a volume of the create is not one of yours. Nothing was made. */
    public static final String VOLUME_NOT_FOUND = "volume_not_found";

    /** 409: a volume of the create is attached to something else. Nothing was made. */
    public static final String VOLUME_IN_USE = "volume_in_use";

    /** 409: a volume of the create is not ready. Nothing was made. */
    public static final String VOLUME_NOT_AVAILABLE = "volume_not_available";

    /** 400: a volume of the create cannot be attached to a sandbox (encrypted, or attachable to several machines). */
    public static final String VOLUME_UNSUPPORTED = "volume_unsupported";

    /** 400: the template takes fewer volumes. Nothing was made. */
    public static final String TOO_MANY_VOLUMES = "too_many_volumes";

    /** 409: volumes cannot be attached to sandboxes on this platform yet. Nothing was made. */
    public static final String VOLUMES_UNAVAILABLE = "volumes_unavailable";

    /** 502: the volumes could not be attached, so no sandbox was made; they stay available. */
    public static final String VOLUME_ATTACH_FAILED = "volume_attach_failed";

    /** 409: a sandbox with volumes is not snapshotted, forked or suspended: pause it instead. */
    public static final String SANDBOX_HAS_VOLUMES = "sandbox_has_volumes";

    // -- a sandbox's lifecycle and the account's spend caps

    /** 409: another change of the sandbox's lifecycle runs; the error's workflowId is that change. */
    public static final String LIFECYCLE_BUSY = "lifecycle_busy";

    /** 409: the sandbox's idle pause cannot be changed on this platform yet. Nothing changed. */
    public static final String IDLE_PAUSE_NOT_CHANGEABLE = "idle_pause_not_changeable";

    /** 409: the sandbox started before its idle pause could be changed. Nothing changed. */
    public static final String IDLE_PAUSE_CHANGE_UNSUPPORTED = "idle_pause_change_unsupported";

    /**
     * 502: the idle pause may have been changed, but the answer was lost. Sending the same change again is safe:
     * {@link Sandboxes#getLifecycle} shows the idle pause it has.
     */
    public static final String IDLE_PAUSE_OUTCOME_UNKNOWN = "idle_pause_outcome_unknown";

    /** 409: the new cap is not above what the sandbox has cost so far. Nothing changed. */
    public static final String MAX_SPEND_BELOW_SPEND = "max_spend_below_spend";

    /** 503: the sandbox's usage was not reported recently enough to change its cap safely. Try again in a few minutes. */
    public static final String USAGE_NOT_CURRENT = "usage_not_current";

    /** 402: the API key's monthly sandbox spend cap is reached. */
    public static final String SPEND_CAP_REACHED = "spend_cap_reached";

    // -- templates built from container images

    /** 409: another template build of the account runs: one runs at a time. Nothing was built. */
    public static final String TEMPLATE_BUILD_IN_PROGRESS = "template_build_in_progress";

    /** 404: no such template build in the account. */
    public static final String TEMPLATE_BUILD_NOT_FOUND = "template_build_not_found";

    /**
     * 429: the account started as many template builds in the last 24 hours as it can. Not the generic rate_limited:
     * the client never sends it again by itself.
     */
    public static final String TEMPLATE_BUILD_RATE_LIMITED = "template_build_rate_limited";

    /** 400: the build was refused as written. Nothing was built. */
    public static final String TEMPLATE_BUILD_REFUSED = "template_build_refused";

    /** 409: templates cannot be built from images on this platform yet. */
    public static final String TEMPLATE_BUILDS_UNAVAILABLE = "template_builds_unavailable";

    /**
     * 409: snapshots of the account need the template (the error's details name them, in "snapshots"): delete those
     * first. Nothing was deleted.
     */
    public static final String TEMPLATE_IN_USE = "template_in_use";

    /** 409: the account keeps the most built templates it can: delete one first. */
    public static final String TEMPLATE_LIMIT_REACHED = "template_limit_reached";

    /** 409: the account already has a template with that name. Nothing was built. */
    public static final String TEMPLATE_NAME_TAKEN = "template_name_taken";

    // -- secrets bound to hosts

    /** 409: another change of the sandbox's secrets runs; the error's workflowId is that change. */
    public static final String SECRETS_CHANGE_BUSY = "secrets_change_busy";

    /** 409: secrets bound to hosts are not available on this platform yet. */
    public static final String SECRETS_UNAVAILABLE = "secrets_unavailable";

    /** 409: the sandbox started before it could have secrets: create a new one with them. Nothing was set. */
    public static final String SECRETS_UNSUPPORTED = "secrets_unsupported";

    /** 400: the secrets were refused as written. Nothing was set. */
    public static final String SECRETS_REFUSED = "secrets_refused";

    /** 409: the sandbox's outbound connections are not filtered, so secrets could not be bound to hosts. */
    public static final String SECRETS_NEED_EGRESS_FILTERING = "secrets_need_egress_filtering";

    /** 502: the secrets were not changed. */
    public static final String SECRETS_FAILED = "secrets_failed";

    /** 502: the secrets may have been changed, but the answer was lost: send the same list again. */
    public static final String SECRETS_OUTCOME_UNKNOWN = "secrets_outcome_unknown";

    // -- SSH and the terminals through the platform

    /** 409: another change of the sandbox's SSH keys runs; the error's workflowId is that change. */
    public static final String SSH_KEYS_BUSY = "ssh_keys_busy";

    /** 409: SSH into sandboxes is not available on this platform yet. Nothing changed. */
    public static final String SSH_UNAVAILABLE = "ssh_unavailable";

    /** 409: the sandbox cannot take SSH keys: its template has no SSH server. Nothing changed. */
    public static final String SSH_UNSUPPORTED = "ssh_unsupported";

    /** 409: every key was removed while this add ran, so it was taken away again. */
    public static final String SSH_KEYS_REVOKED = "ssh_keys_revoked";

    /** 400: the key was refused. Nothing changed. */
    public static final String SSH_KEY_REFUSED = "ssh_key_refused";

    /** 502: the sandbox could not set its SSH server up: {@link Sandboxes#getSsh} shows its keys. */
    public static final String SSH_FAILED = "ssh_failed";

    /** 502: the keys may have been changed, but the answer was lost: {@link Sandboxes#getSsh} shows them. */
    public static final String SSH_OUTCOME_UNKNOWN = "ssh_outcome_unknown";

    /** 403: the sandbox's own rules refused it. */
    public static final String DENIED_BY_SANDBOX_RULES = "denied_by_sandbox_rules";

    /** 409: a terminal for this sandbox is not available on this platform yet. */
    public static final String TERMINAL_UNAVAILABLE = "terminal_unavailable";

    /** 409: the sandbox's sessions through the platform cannot be ended on demand yet. */
    public static final String SESSIONS_NOT_CLOSABLE = "sessions_not_closable";

    /**
     * 502: the signal may have been sent to the background command, but its answer was lost:
     * {@link Sandboxes#getCommand} shows whether it ended.
     */
    public static final String COMMAND_STOP_UNCONFIRMED = "command_stop_unconfirmed";

    // -- a sandbox with no end (timeout_s 0 at a create or an extend: Sandboxes#NO_END)

    /**
     * 403: a sandbox with no end needs a card on the account. Nothing was made or changed: add a payment method, or
     * give a lifetime in seconds (an account with no card: at most 30 days).
     */
    public static final String NO_END_NEEDS_CARD = "no_end_needs_card";

    /**
     * 503: a sandbox with no end cannot be made or kept right now. No sandbox was kept, and an existing one keeps the
     * end it had: try again later, or give a lifetime in seconds and extend it with no end later.
     */
    public static final String NO_END_UNAVAILABLE = "no_end_unavailable";

    // -- the account's free sandbox (CreateSandboxInput#free)

    /**
     * 403: what the free sandbox does not take. At its create: it is 1 vCPU and 1 GB of memory from a template, with its
     * template's disk, so it takes no snapshot, other vcpus or memoryMb, diskGb, isPublic, networkId, volumes or
     * maxSpend, and no end ({@link Sandboxes#NO_END}). At an extend: no end, since it lives at most 30 days after its
     * create. At a lifecycle change: no maxSpend, since it costs nothing. Nothing was made or changed.
     */
    public static final String FREE_SANDBOX_OPTIONS = "free_sandbox_options";

    /** 403: the free sandbox is created through the redu MCP only. Nothing was made. */
    public static final String FREE_SANDBOX_MCP_ONLY = "free_sandbox_mcp_only";

    /** 403: the account already has its free sandbox, one at a time: use it, or delete it to make another. */
    public static final String FREE_SANDBOX_EXISTS = "free_sandbox_exists";

    /**
     * 409: the account's free sandbox is being created: its request (GET /v1/sandboxes/requests/{workflow_id}, named in
     * the hint) answers with it once it runs.
     */
    public static final String FREE_SANDBOX_CREATING = "free_sandbox_creating";

    /**
     * 402: the free sandbox has used its hours for this calendar month (UTC): a new one can be made from the 1st of
     * the next month.
     */
    public static final String FREE_SANDBOX_HOURS_USED = "free_sandbox_hours_used";

    /**
     * 403: the free sandbox keeps its size, so a resize of it is refused. Nothing changed: create a paid sandbox of the
     * size you need, or fork it into a paid copy.
     */
    public static final String FREE_SANDBOX_SIZE = "free_sandbox_size";

    /**
     * 403: the account cannot have a free sandbox now: its setup is not complete. Nothing was made or changed.
     * {@link SandboxLimits#freeSandbox()} says so too, with available false and this code as its reason.
     */
    public static final String FREE_SANDBOX_UNAVAILABLE = "free_sandbox_unavailable";
}

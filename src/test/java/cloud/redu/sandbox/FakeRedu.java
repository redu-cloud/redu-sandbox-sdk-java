package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A local HTTP server that answers /v1/sandboxes as the redu API does, for the tests. It is a Java port of
 * redu-sandbox-sdk-go fake_test.go (itself a port of redu-sandbox-sdk-ts test/fake-redu.ts). Its answers follow the
 * redu API as of 1 Dec 2026: each route with its checks in their order, the shapes of its answers, its error codes,
 * messages and hints, and the requests that answer 202 and are read again until they end. Files and background
 * commands answer as the sandbox service's own API does, since redu forwards those. Memory sizes start at 1024 MB. The
 * free sandbox never has no end, and lives at most 30 days after its create.
 *
 * <p>What the fake does NOT model: how the platform runs a request (a request is "running" for a number of reads the
 * test chooses), the sandbox service, billing gates other than an injected answer, and the real wait of about 40 s (a
 * 202 comes at once).
 */
final class FakeRedu implements AutoCloseable {
    static final ObjectMapper M = new ObjectMapper();

    // The fake's API keys: 64 hex characters, as redu makes them.
    static final String KEY_OK = "a".repeat(64);
    static final String KEY_OTHER = "b".repeat(64);
    static final String KEY_STAR = "c".repeat(64);
    static final String KEY_CLOSED = "d".repeat(64);
    static final String KEY_NOPE = "e".repeat(64);
    static final String SESSION_TOKEN = "session-token";

    record Ans(int status, String code, String message, String hint, Map<String, Object> extra) {
        Ans(int status, String code, String message, String hint) {
            this(status, code, message, hint, null);
        }

        Ans withHint(String h) {
            return new Ans(status, code, message, h, extra);
        }

        /** This answer with fields beyond code, message and hint in its error (a template's snapshots, ...). */
        Ans withExtra(Map<String, Object> x) {
            return new Ans(status, code, message, hint, x);
        }
    }

    static final String EXEC_RERUN = "A command is sent to its sandbox within 30 seconds of its request or never, "
            + "and one already sent may still start later: check its effects with another command before running it again.";

    // the ones the fake answers with
    static final Ans NOT_FOUND = new Ans(404, "sandbox_not_found", "No such sandbox in your account.",
            "GET /v1/sandboxes lists your sandboxes. A sandbox is deleted by itself when its timeout_s runs out.");
    static final Ans TEMPLATE_NOT_FOUND = new Ans(400, "template_not_found", "No such sandbox template.",
            "GET /v1/sandboxes/templates lists the templates you can use.");
    static final Ans NOT_RUNNING = new Ans(409, "sandbox_not_running", "The sandbox is not running.",
            "GET /v1/sandboxes/:id shows its status. Create a new sandbox if this one has ended.");
    static final Ans QUOTA = new Ans(409, "quota_exceeded",
            "Your account has reached its sandbox limits (sandboxes, vCPUs, memory or disk).",
            "Delete a sandbox you no longer need (DELETE /v1/sandboxes/:id), then try again.");
    static final Ans BUSY = new Ans(429, "sandbox_busy", "Too many commands are running in your sandboxes at once.",
            "Retry in a moment, or run fewer commands at the same time.");
    static final Ans OUTCOME_UNKNOWN = new Ans(502, "exec_outcome_unknown",
            "The command may have run, or may still run, but its result was lost.", EXEC_RERUN);
    static final Ans NOT_STARTED = new Ans(503, "exec_not_started",
            "The command was not run: it was never sent to its sandbox.",
            "Nothing ran, so it is safe to run it again. If this keeps happening, try again in a few minutes.");
    static final Ans RESULT_LOST = new Ans(502, "exec_result_lost",
            "The command ran, but the sandbox could not return its result.",
            "It ran: check its effects with another command before running it again.");
    static final Ans NOT_PUBLIC = new Ans(409, "sandbox_not_public",
            "This sandbox cannot have a public name: it was created without \"public\": true.",
            "Create a sandbox with \"public\": true (POST /v1/sandboxes), then give it a name with POST /v1/sandboxes/:id/dns.");
    static final Ans ENDING = new Ans(409, "sandbox_ending",
            "The sandbox is being deleted or has ended, so it cannot have a new public name.",
            "Create a new public sandbox (POST /v1/sandboxes with \"public\": true) and name that one.");
    static final Ans FAILED = new Ans(500, "sandbox_request_failed", "The sandbox request failed.",
            "Try again in a moment. If it keeps failing, write to support@redu.cloud.");
    static final Ans TERMINAL_NOT_STARTED = new Ans(502, "terminal_not_started",
            "The terminal did not start in the sandbox.", null);
    static final Ans DELETING = new Ans(409, "sandbox_deleting", "The sandbox is being deleted.",
            "GET /v1/sandboxes/:id shows it until it is gone.");
    static final Ans SUSPENDED = new Ans(409, "sandbox_suspended",
            "The sandbox is suspended to disk, so it cannot be paused.",
            "It is not charged for memory while suspended. POST /v1/sandboxes/:id/resume runs it again.");
    static final Ans CANNOT_SUSPEND = new Ans(409, "sandbox_cannot_suspend", "The sandbox cannot be suspended right now.",
            "A command or a file transfer may be running in it, it may be changing state, or it was created a moment ago: try again in a minute.");
    static final Ans RESUME_UNAVAILABLE = new Ans(409, "sandbox_resume_unavailable",
            "The sandbox cannot be resumed right now. It stays suspended, with its memory and files kept.",
            "Try again in a few minutes.");
    static final Ans FILE_NOT_FOUND = new Ans(404, "file_not_found", "No such file in the sandbox.", null);
    static final Ans COMMAND_NOT_FOUND = new Ans(404, "command_not_found", "No such command in this sandbox.",
            "GET /v1/sandboxes/:id/commands lists the running commands and the last 32 that ended.");
    static final Ans COMMANDS_BUSY = new Ans(429, "sandbox_busy", "16 commands are running in this sandbox already.",
            "Wait for one to end, or stop one (DELETE /v1/sandboxes/:id/commands/:command_id).");
    static final Ans REQUEST_NOT_FOUND = new Ans(404, "sandbox_request_not_found",
            "No such sandbox request in your account.", "Use the workflow_id that a create or a delete answered with 202.");
    static final Ans KEY_REUSED = new Ans(409, "idempotency_key_reused",
            "This Idempotency-Key was already used for a different command.",
            "Send a new Idempotency-Key with each new command.");
    static final Ans PORT_NAMED = new Ans(409, "port_already_named",
            "That port of the sandbox already has a public name, or one is being added.",
            "GET /v1/sandboxes/:id lists its names (dns).");
    static final Ans NAME_NOT_FOUND = new Ans(404, "sandbox_dns_not_found", "No such public name on this sandbox.",
            "GET /v1/sandboxes/:id lists its names (dns), each with its id.");
    // snapshots and forks
    static final Ans SNAPSHOT_NOT_FOUND = new Ans(404, "snapshot_not_found", "No such snapshot in your account.",
            "GET /v1/sandboxes/snapshots lists your snapshots.");
    static final Ans SNAPSHOT_LIMIT = new Ans(409, "snapshot_limit_reached", "Your account holds the most snapshots it can.",
            "Delete a snapshot you no longer need (DELETE /v1/sandboxes/snapshots/:snapshot_id), then take this one again.");
    static final Ans SNAPSHOT_SANDBOX_BUSY = new Ans(409, "sandbox_busy_for_snapshot",
            "A snapshot cannot be taken while a command runs in the sandbox.",
            "Take it when its commands and file transfers have ended. Nothing was taken.");
    static final Ans SNAPSHOT_NOT_POSSIBLE = new Ans(409, "snapshot_not_possible",
            "This sandbox cannot be snapshotted now: it is not running, or its template does not support snapshots.",
            "A snapshot is taken of a running or paused sandbox: resume a suspended one first.");
    static final Ans SNAPSHOT_NOT_TAKEN = new Ans(503, "snapshot_not_taken", "The snapshot was not taken. Nothing was kept.",
            "It is safe to try again.");
    static final Ans SNAPSHOT_OUTCOME_UNKNOWN = new Ans(503, "snapshot_outcome_unknown",
            "The snapshot may have been taken, but its answer was lost and it could not be confirmed.",
            "Wait a few minutes before you take another.");
    static final Ans SNAPSHOT_UNAVAILABLE = new Ans(409, "snapshot_unavailable",
            "That snapshot cannot be used now: it is being taken, deleted, or failed.",
            "GET /v1/sandboxes/snapshots shows its status: a sandbox is created from an available one.");
    static final Ans SNAPSHOT_SERVER_UNAVAILABLE = new Ans(503, "snapshot_server_unavailable",
            "The server that keeps this snapshot cannot start a sandbox from it right now.",
            "Nothing was made. Try again in a few minutes, or create the sandbox from a template.");
    static final Ans SNAPSHOT_DELETING = new Ans(409, "snapshot_deleting", "The snapshot is being taken or deleted right now.",
            "Try again in a minute. GET /v1/sandboxes/snapshots shows its status.");
    static final Ans FORK_NOT_NOW = new Ans(409, "fork_not_now",
            "The sandbox cannot be copied right now: a command or a file transfer is running in it.",
            "Fork it again once that has ended: a sandbox is copied between commands.");
    static final Ans FORK_UNSUPPORTED = new Ans(409, "fork_unsupported", "This sandbox cannot be copied.",
            "Its template does not take copies, or no longer takes new sandboxes.");
    static final Ans NETWORK_NOT_FOUND = new Ans(404, "network_not_found", "No such private network in your account.",
            "GET /v1/private_networks lists your private networks: give the id of one of them as network_id. "
                    + "Nothing was made.");
    static final Ans RESIZE_NOT_AVAILABLE = new Ans(409, "resize_not_available",
            "This sandbox cannot be resized: its template does not allow resizing. Nothing changed.",
            "Its size was set when it was created: create a new sandbox at the size you need.");
    static final Ans RESIZE_BUSY = new Ans(409, "resize_busy", "This sandbox is being resized already.",
            "Wait for it, then try again.");
    static final Ans RESIZE_OUT_OF_RANGE = new Ans(400, "resize_out_of_range",
            "That size is outside what this sandbox can be resized to. Nothing changed.",
            "Its template sets the range: vCPUs from 1 up to a maximum, memory from a floor up to a maximum in 2 MB steps.");
    // a change of egress rules
    static final Ans EGRESS_CHANGE_UNAVAILABLE = new Ans(409, "egress_change_unavailable",
            "A sandbox's egress rules cannot be changed while it runs on this platform yet: that needs a platform "
                    + "update. Nothing changed.",
            "The sandbox keeps the rules it was created with. To use other rules now, create a sandbox with them "
                    + "(POST /v1/sandboxes with \"egress\").");
    static final Ans EGRESS_CHANGE_BUSY = new Ans(409, "egress_change_busy",
            "A change of this sandbox's egress rules is already under way.", "Wait for it, then send yours again.");
    static final Ans EGRESS_ENDING = new Ans(409, "sandbox_ending",
            "The sandbox is being deleted or has ended, so its egress rules cannot be changed.",
            "Create a new sandbox with the egress rules you need (POST /v1/sandboxes with \"egress\").");
    static final Ans EGRESS_SUSPENDED = new Ans(409, "sandbox_suspended",
            "The sandbox is suspended to disk, so its egress rules cannot be changed now. Nothing changed.",
            "Resume it (POST /v1/sandboxes/:id/resume), then change them.");
    // volumes at create
    static final Ans VOLUME_NOT_FOUND = new Ans(404, "volume_not_found", "No such volume in your account.",
            "GET /v1/volumes/list lists your volumes. Nothing was made.");
    static final Ans VOLUME_IN_USE = new Ans(409, "volume_in_use", "That volume is attached to something else.",
            "Detach it first, or give another volume. Nothing was made.");
    static final Ans VOLUMES_UNAVAILABLE = new Ans(409, "volumes_unavailable", "Volumes cannot be attached to sandboxes yet.",
            "Create the sandbox without volumes, and copy files in with PUT /v1/sandboxes/:id/files. Nothing was made.");
    /**
     * Volumes of proj-a's for a create's volumes: every other well-formed id is one of its available volumes, this one
     * is not in its account, and this one is attached to something else.
     */
    static final String MISSING_VOLUME = "44444444-4444-4444-8444-444444444444";
    static final String BUSY_VOLUME = "55555555-5555-4555-8555-555555555555";
    /** A private network of proj-a's (GET /v1/private_networks), for a create's network_id. */
    static final String NETWORK_ID = "22222222-2222-4222-8222-222222222222";
    static final Pattern AUDIT_KIND = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)*$");
    static final Ans FORK_NO_ROOM = new Ans(503, "fork_no_room", "There is no room for a copy of this sandbox right now.",
            "Try again in a few minutes, or create a new sandbox.");
    // as of 27 Nov 2026: lifecycle, ended sandboxes, template builds, secrets, SSH
    static final Ans IDLE_PAUSE_NOT_CHANGEABLE = new Ans(409, "idle_pause_not_changeable",
            "A sandbox's idle pause cannot be changed while it lives on this platform yet: that needs a platform update. "
                    + "Nothing changed.",
            "Leave idle_pause_s out to change the rest. For another idle pause now, create a sandbox with it (POST "
                    + "/v1/sandboxes with \"idle_pause_s\"), or fork this one with it (POST /v1/sandboxes/:id/fork with "
                    + "\"idle_pause_s\").");
    static final Ans IDLE_PAUSE_OUTCOME_UNKNOWN = new Ans(502, "idle_pause_outcome_unknown",
            "The idle pause may have been changed, but the answer was lost.",
            "Send the same change again: it is safe. GET /v1/sandboxes/:id/lifecycle shows the idle pause the sandbox has.");
    static final Ans MAX_SPEND_BELOW_SPEND = new Ans(409, "max_spend_below_spend",
            "That max_spend is not above what the sandbox has cost so far, with a small margin for the usage not yet "
                    + "reported, so it would be deleted at once. Nothing changed.",
            "GET /v1/sandboxes/:id/lifecycle shows its spend: give a max_spend comfortably above it, or null for no cap. "
                    + "To stop the sandbox now, delete it (DELETE /v1/sandboxes/:id).");
    static final Ans ENDED_NOT_FOUND = new Ans(404, "sandbox_not_found",
            "No sandbox of your account by this id ended in the last 7 days.",
            "GET /v1/sandboxes?state=ended lists the sandboxes that ended in the last 7 days; GET /v1/sandboxes lists "
                    + "the live ones.");
    static final Ans TEMPLATE_BUILD_IN_PROGRESS = new Ans(409, "template_build_in_progress",
            "Another template build of your account is still running: one runs at a time. Nothing was built.",
            "GET /v1/sandboxes/templates/builds shows it: wait for it to finish, or cancel it (DELETE "
                    + "/v1/sandboxes/templates/builds/:build_id), then build again.");
    static final Ans TEMPLATE_NAME_TAKEN = new Ans(409, "template_name_taken",
            "Your account already has a template with that name. Nothing was built.",
            "Pick another name, or delete that template first (DELETE /v1/sandboxes/templates/:template_id).");
    static final Ans TEMPLATE_BUILD_RATE_LIMITED = new Ans(429, "template_build_rate_limited",
            "Your account has started as many template builds in the last 24 hours as it can. Nothing was started.",
            "Try again later: builds started in the last 24 hours count, finished, failed or cancelled.");
    static final Ans TEMPLATE_BUILD_NOT_FOUND = new Ans(404, "template_build_not_found",
            "No such template build in your account.", "GET /v1/sandboxes/templates/builds lists your builds.");
    static final Ans PRIVATE_TEMPLATE_NOT_FOUND = new Ans(404, "template_not_found",
            "No such template of yours: only a template your account built can be deleted.",
            "GET /v1/sandboxes/templates/builds lists your builds, each with the template_id of the template it made.");
    static final Ans TEMPLATE_IN_USE = new Ans(409, "template_in_use",
            "Snapshots of your account were made from sandboxes of this template, and need it. Nothing was deleted.",
            "Delete those snapshots first (DELETE /v1/sandboxes/snapshots/:snapshot_id; snapshots names them), then "
                    + "delete the template.");
    static final Ans SECRETS_UNSUPPORTED = new Ans(409, "secrets_unsupported",
            "This sandbox started before it could have secrets bound to hosts. Nothing was set.",
            "Create a new sandbox with its secrets (POST /v1/sandboxes with \"secrets\").");
    static final Ans SECRETS_OUTCOME_UNKNOWN = new Ans(502, "secrets_outcome_unknown",
            "The sandbox's secrets may have been changed, but the answer was lost.",
            "Send the same secrets again: the same list twice is one change. GET /v1/sandboxes/:id lists the names it has.");
    static final Ans SSH_UNAVAILABLE = new Ans(409, "ssh_unavailable",
            "SSH into sandboxes is not available on this platform yet. Nothing changed.",
            "Run commands with POST /v1/sandboxes/:id/exec, or open a terminal with POST /v1/sandboxes/:id/terminal.");
    static final Ans SSH_UNSUPPORTED = new Ans(409, "ssh_unsupported",
            "This sandbox cannot take SSH keys: its template has no SSH server, or the machine it runs on cannot set "
                    + "keys yet. Nothing changed.",
            "Open a terminal instead (POST /v1/sandboxes/:id/terminal), or create a sandbox from a template with an SSH "
                    + "server (openssh-server).");
    /** The API's notes on SSH and sessions, shortened; the terminals-not-closed note. */
    static final String SSH_CONNECT_NOTE = "To connect: add your public key (POST /v1/sandboxes/:id/ssh/keys), add the "
            + "lines of known_hosts to ~/.ssh/known_hosts, add ssh_config to ~/.ssh/config, and run ssh.";
    static final String STREAM_SSH_NOTE = "One SSH connection to the sandbox's SSH server, over a websocket: open url "
            + "within 60 seconds, once.";
    static final String STREAM_TERMINAL_NOTE = "A root shell in the sandbox, over a websocket: open url within 60 "
            + "seconds, once.";
    static final String TERMINALS_NOT_CLOSED = "This closes the web terminal only. A terminal opened through the "
            + "platform (kind websocket) is not ended by it: it ends when its connection closes, after its "
            + "idle_timeout_s with no byte either way (at most 3600 seconds), or when the sandbox is deleted. To end "
            + "every session for certain, delete the sandbox.";
    /** The active build states. */
    static final Set<String> BUILD_ACTIVE = Set.of("queued", "pulling", "unpacking", "building", "uploading",
            "registering");
    /** A host key of every sandbox's SSH server, as the fake shows it. */
    static final String HOST_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFakeHostKeyOfTheSandbox";

    static final String KEYED_RAN_NOTHING_HINT = "Nothing ran, so it is safe to run it again with a new "
            + "Idempotency-Key: this key keeps this answer for about a day.";
    // for the codes the fake can end a run with
    static final Set<String> RAN_NOTHING = Set.of("sandbox_not_found", "sandbox_not_running", "sandbox_busy",
            "sandboxes_unavailable", "exec_not_started", "sandbox_request_failed");

    static final String TERMINAL_NOTE = "Open the url in a browser and sign in with username and password: a root "
            + "shell in the sandbox. The password is shown only now and is not kept anywhere.";
    static final Map<String, String> CLOSE_NOTE = Map.of(
            "stopped", "The terminal was running and is stopped.",
            "none", "No terminal was running in the sandbox, so none was stopped.",
            "not_stopped", "The terminal could NOT be stopped: the sandbox is paused or not running, or the stop failed.");
    static final String CLOSE_HINT = "Close it again once the sandbox runs, or delete the sandbox.";

    // an account with no card lives at most 30 days, whatever the platform's setting; one request asks at
    // most 365 days at once
    static final long NO_CARD_LIFETIME_S = 30L * 86400;
    static final long LIFETIME_CEILING_S = 365L * 86400;

    // the answers about a sandbox with no end
    static final Ans NO_END_NEEDS_CARD = new Ans(403, "no_end_needs_card",
            "A sandbox with no end (timeout_s 0) needs a card on the account. Nothing was made or changed.",
            "Add a payment method on the console billing page (/category/user/payment), or give timeout_s in seconds: a "
                    + "sandbox of an account with no card lives at most 30 days.");
    static final Ans NO_END_UNAVAILABLE = new Ans(503, "no_end_unavailable", "A sandbox with no end cannot be made or "
            + "kept right now. No sandbox was kept, and an existing one keeps the end it had.", "Try again in a few minutes, "
            + "or give timeout_s in seconds instead (GET /v1/sandboxes/limits says how long) and extend it later.");
    static final String NO_END_WITH_VOLUMES_TEXT = "timeout_s 0 (a sandbox with no end) cannot be given to a sandbox with "
            + "volumes attached: give timeout_s in seconds instead.";

    // the free sandbox's size, its hours, and its refusals
    static final int FREE_HOURS = 50;
    static final double FREE_SECONDS = FREE_HOURS * 3600.0;
    static final String CARD_HINT = "connect a payment method on the console billing page (/category/user/payment) to "
            + "create paid sandboxes";
    static final Ans FREE_MCP_ONLY = new Ans(403, "free_sandbox_mcp_only",
            "The free sandbox is created through the redu MCP only.",
            "Ask your agent to create it with the redu MCP (create_sandbox), or " + CARD_HINT + ".");
    static final Ans FREE_OPTIONS = new Ans(403, "free_sandbox_options", "The free sandbox is 1 vCPU and 1 GB of memory, "
            + "made from a template with its template's disk: it takes no snapshot, other vcpus or memory_mb, disk_gb, "
            + "public, network_id, volumes or max_spend, and no end (timeout_s 0).",
            "Leave those out (or ask vcpus 1 and memory_mb 1024); or " + CARD_HINT + ", of any size.");
    // timeout_s 0 at the free sandbox's extend, the same code as what its create does not take
    static final Ans FREE_NO_END = new Ans(403, "free_sandbox_options", "The free sandbox takes no end (timeout_s 0): it "
            + "lives at most 30 days after its create, and its hours are limited each month. Nothing was changed.",
            "Give timeout_s in seconds, 60 to " + NO_CARD_LIFETIME_S + "; a paid sandbox can have no end where the platform "
                    + "offers it.");
    // the free sandbox's max_spend refusal (a lifecycle change) and free_sandbox_size (a resize)
    static final Ans FREE_NO_MAX_SPEND = new Ans(403, "free_sandbox_options",
            "The free sandbox costs nothing, so it takes no max_spend.",
            "Leave max_spend out; its hours are limited instead (GET /v1/sandboxes/limits free_sandbox).");
    static final Ans FREE_NOT_RESIZABLE = new Ans(403, "free_sandbox_size",
            "The free sandbox stays at 1 vCPU and 1 GB of memory.", "Create a paid sandbox of the size you need (it needs a "
                    + "payment method on the account), or fork this one into a paid copy.");
    static final Ans TRIAL_EXHAUSTED = new Ans(402, "trial_exhausted",
            "Your seven-day free trial has expired, and with it the free sandbox.",
            "Add a verified card to continue: " + CARD_HINT + ", and the free sandbox comes back every month.");
    // the free sandbox of an account whose setup is not complete
    static final Ans FREE_UNAVAILABLE = new Ans(403, "free_sandbox_unavailable",
            "This account has no free sandbox: its setup is not complete.", "Complete the account's setup, then try again.");
    static final String FREE_COUNTED_TEXT = "Running and paused time counts (asleep is paused); suspended time does not. "
            + "50 hours a calendar month (UTC), across the account's free sandboxes of that month.";
    static final String FREE_AT_LIMIT_TEXT = "When the month's 50 hours are used, the free sandbox is deleted (within a few "
            + "minutes) and no new one can be made until the 1st of the next month (UTC).";

    static Ans freeExists(String id) {
        return new Ans(403, "free_sandbox_exists", "This account already has its free sandbox (" + id + "): one at a time.",
                "Use it, or delete it (DELETE /v1/sandboxes/" + id + ") to make another; or " + CARD_HINT + ".");
    }

    static Ans freeCreatingAnswer(String wf) {
        return new Ans(409, "free_sandbox_creating", "This account's free sandbox is being created.",
                "GET " + requestPath(wf) + " answers with it once it is running, or says why the create failed.");
    }

    /** The start of the next calendar month (UTC): when the free sandbox's hours count again. */
    static Instant nextMonthStart() {
        return java.time.LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1).plusMonths(1)
                .atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
    }

    static double hoursOf(double seconds) {
        return Math.round(Math.max(0, seconds) / 3600 * 100) / 100.0;
    }

    static Ans freeHoursUsed(double seconds) {
        return new Ans(402, "free_sandbox_hours_used", "This account's free sandbox has used its " + FREE_HOURS
                + " hours for this month (" + hoursOf(seconds) + " hours counted).", "A new one can be made from "
                + nextMonthStart() + " (the 1st, UTC); or " + CARD_HINT + ".");
    }

    /**
     * A create's body asks for what the free sandbox does not take, no end included
     * (it never has one).
     */
    static boolean freeOptionsProblem(JsonNode b) {
        return b.has("snapshot") || (b.has("vcpus") && b.get("vcpus").asInt() != 1)
                || (b.has("memory_mb") && b.get("memory_mb").asInt() != 1024) || b.has("disk_gb")
                || b.path("public").asBoolean(false) || b.has("network_id") || b.path("volumes").size() > 0
                || b.has("max_spend") || (b.has("timeout_s") && b.get("timeout_s").asLong() == 0);
    }
    static final Map<String, Integer> SIGNAL_NUMBERS = Map.of("TERM", 15, "KILL", 9, "INT", 2, "HUP", 1, "QUIT", 3,
            "USR1", 10, "USR2", 12);

    static final String UUID_PAT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    static final Pattern UUID_RE = Pattern.compile("(?i)^" + UUID_PAT + "$");
    static final Pattern REQUEST_ID_RE = Pattern.compile("(?i)^sandbox-(create-" + UUID_PAT + "|delete-" + UUID_PAT
            + "-" + UUID_PAT + "|dns-add-" + UUID_PAT + "-\\d{1,5}|dns-remove-" + UUID_PAT + "-\\d{1,10}-" + UUID_PAT
            + "|terminal-" + UUID_PAT + "|extend-" + UUID_PAT + "-" + UUID_PAT + "|state-" + UUID_PAT
            + "|snapshot-" + UUID_PAT + "|snapshot-delete-" + UUID_PAT + "-" + UUID_PAT + "|fork-" + UUID_PAT
            + "|resize-" + UUID_PAT + "|egress-rules-" + UUID_PAT + "|lifecycle-" + UUID_PAT + "|template-build-"
            + UUID_PAT + "|template-delete-" + UUID_PAT + "-" + UUID_PAT + "|secrets-" + UUID_PAT + "|ssh-keys-" + UUID_PAT
            + "|ssh-revoke-" + UUID_PAT + ")$");
    static final Pattern HEX64 = Pattern.compile("(?i)^[0-9a-f]{64}$");

    // ------------------------------------------------------------------------------------------------------------
    // state

    record Account(String project, boolean allowed, List<String> scopes) {
    }

    static final class FName {
        String id;
        String domain;
        int port;
        String url;

        Map<String, Object> view() {
            return obj("id", id, "domain", domain, "port", port, "url", url);
        }
    }

    final class FSandbox {
        String id = UUID.randomUUID().toString();
        String name;
        String template = "ubuntu-node";
        String status = "running";
        Instant createdAt = Instant.now();
        Instant expiresAt = createdAt.plusSeconds(3600);
        boolean isPublic;
        String publicAddress;
        List<FName> dns = new ArrayList<>();
        Double maxSpend;
        Double spend;
        String fromSnapshot;
        String forkedFrom;
        JsonNode egress; // the normalized policy, or null: everything allowed
        String egressUpdatedAt;
        int vcpus = 1;
        int memoryMb = 1024;
        int diskGb = 4;
        Integer idlePauseS; // its idle pause as the sandbox service reports it, or null: none reported
        List<Map<String, Object>> secrets; // its secrets' names and hosts (never a value), or null: none
        String networkId;
        List<Map<String, Object>> volumes; // as every read shows them, or null: none
        Map<String, Object> resizeRange; // the sandbox service's own range, or null: not reported
        boolean resizeRangeNull; // answered "resize_range": null: the service reports that it cannot be resized
        boolean free; // the account's free sandbox: every read says "free": true

        /** Its end, or null: a sandbox with no end (expiresAt null). */
        String expiresAtText() {
            return expiresAt == null ? null : expiresAt.toString();
        }

        /**
         * Its start plus the platform's longest life; null for a sandbox with no end, or where
         * the platform has no cap.
         */
        String maxExpiresAtText() {
            return expiresAt == null || maxLifetimeDays == 0 ? null
                    : createdAt.plusSeconds(maxLifetimeDays * 86400L).toString();
        }

        Map<String, Object> view() {
            Map<String, Object> m = obj("id", id, "name", name, "template", template, "status", status, "created_at",
                    createdAt.toString(), "expires_at", expiresAtText(), "max_expires_at", maxExpiresAtText());
            if (free) {
                m.put("free", true);
            }
            if (sizes) { // its size, as the sandbox service has it now (20 Nov 2026)
                m.put("vcpus", vcpus);
                m.put("memory_mb", memoryMb);
                m.put("disk_gb", diskGb);
            }
            if (networkId != null) {
                m.put("network_id", networkId);
            }
            if (volumes != null) {
                m.put("volumes", volumes);
            }
            if (resizeRange != null || resizeRangeNull) {
                m.put("resize_range", resizeRange);
            }
            if (isPublic) {
                m.put("public", true);
            }
            if (publicAddress != null) {
                m.put("public_address", publicAddress);
            }
            if (!dns.isEmpty()) {
                List<Object> l = new ArrayList<>();
                dns.forEach(n -> l.add(n.view()));
                m.put("dns", l);
            }
            if (spendCaps) {
                m.put("spend", spend == null ? 0 : spend);
                m.put("max_spend", maxSpend);
                m.put("spend_updated_at", null);
            }
            if (fromSnapshot != null) {
                m.put("from_snapshot", fromSnapshot);
            }
            if (forkedFrom != null) {
                m.put("forked_from", forkedFrom);
            }
            if (idlePauseS != null) {
                m.put("idle_pause_s", idlePauseS);
            }
            if (secrets != null) {
                m.put("secrets", secrets);
            }
            if (egressRules) { // a sandbox without rules reads as allow-all
                m.put("egress", egress == null
                        ? obj("default_action", "allow", "rules", List.of(), "updated_at", null)
                        : obj("default_action", egress.get("default_action").asText(), "rules", egress.get("rules"),
                                "updated_at", egressUpdatedAt));
            }
            return m;
        }
    }

    /** A snapshot, as redu keeps it and answers it. */
    static final class FSnapshot {
        String id = UUID.randomUUID().toString();
        String project;
        String name;
        String sandboxId;
        String template;
        String status = "available";
        int vcpus;
        int memoryMb;
        int diskGb;
        String createdAt = Instant.now().toString();

        Map<String, Object> view() {
            return obj("id", id, "name", name, "sandbox_id", sandboxId, "template", template, "status", status, "vcpus",
                    vcpus, "memory_mb", memoryMb, "disk_gb", diskGb, "size_bytes", 5_368_709_120L, "created_at",
                    createdAt, "price", obj("currency", "GBP", "per_gb_month", 0.07, "per_month", 0.35));
        }
    }

    /** One record of a sandbox's event log: a connection event, or null for any other record (a command's). */
    record LogRecord(long seq, Map<String, Object> event) {
    }

    /** One record of a sandbox's audit log: its own text, or a withheld record (as redu answers it). */
    record AuditRecord(long seq, String kind, String text, Map<String, Object> withheld) {
    }

    static final class Row {
        FSandbox sb;
        String project;
        boolean deleted;
        boolean deleting;
        boolean terminal;
        FSsh ssh;
    }

    /** A sandbox's SSH server and its authorized keys. */
    static final class FSsh {
        String server = "stopped";
        List<Map<String, Object>> keys = new ArrayList<>();
    }

    /** As the platform keeps a build. */
    static final class FBuild {
        String id = UUID.randomUUID().toString();
        String project;
        String name;
        String image;
        String status = "queued";
        String templateId;
        String digest;
        String error;
        Long sizeBytes;
        Integer vcpus;
        Integer memoryMb;
        Integer diskGb;
        boolean cancelRequested;
        String createdAt = Instant.now().toString();
        String startedAt;
        String finishedAt;
        StringBuilder log = new StringBuilder();

        Map<String, Object> view(boolean withLog) {
            Map<String, Object> m = obj("id", id, "name", name, "image", image, "status", status, "template_id",
                    templateId, "digest", digest, "error", error, "size_bytes", sizeBytes, "vcpus", vcpus, "memory_mb",
                    memoryMb, "disk_gb", diskGb, "cancel_requested", cancelRequested, "created_at", createdAt,
                    "started_at", startedAt, "finished_at", finishedAt, "price", obj("currency", "GBP", "per_gb_month",
                            0.07, "per_month", sizeBytes == null ? null
                                    : Math.round(0.07 * sizeBytes / (1L << 30) * 1e6) / 1e6));
            if (withLog) {
                m.put("log", log.toString());
            }
            return m;
        }
    }

    /** A template a build of the account made, with the snapshots that need it. */
    static final class FTemplate {
        String project;
        String name;
        final List<Map<String, Object>> snapshots = new ArrayList<>();
    }

    /** A sandbox that ended, as redu's record keeps it. */
    record EndedRow(String project, Map<String, Object> view) {
    }

    /** A session through the platform's websocket, open until a close or a removal of every key ends it. */
    record OpenSession(String sandbox, String token, String kind) {
    }

    static final class Workflow {
        String project;
        int reads;
        Object value;
        Ans failure;
        Runnable onDone;
        String typ = "";
    }

    /** What each request that reaches a command's run is answered with, in order; the last repeats. */
    record ExecStep(boolean pending, Map<String, Object> result, Ans answer) {
        static ExecStep ok(Object... kv) {
            return new ExecStep(false, obj(kv), null);
        }

        static ExecStep waiting() {
            return new ExecStep(true, null, null);
        }

        static ExecStep fail(Ans a) {
            return new ExecStep(false, null, a);
        }
    }

    static final class ExecRun {
        String project;
        String digest;
        List<ExecStep> steps;
        int served;
        FCommand command;
    }

    /** One step of a background command's life, applied at each read of it: output, then perhaps its end. */
    record CommandStep(String stdout, String stderr, Integer exit, String lost) {
    }

    static final class FCommand {
        String id = UUID.randomUUID().toString();
        String sandbox;
        String cmdline;
        String status = "running";
        Integer pid;
        Integer exitCode;
        Integer sig;
        String errText;
        String startedAt = Instant.now().toString();
        String endedAt;
        Double durationMs;
        Map<String, byte[]> out = new HashMap<>(Map.of("stdout", new byte[0], "stderr", new byte[0]));
        Map<String, Long> dropped = new HashMap<>(Map.of("stdout", 0L, "stderr", 0L));
        List<CommandStep> script = new ArrayList<>();

        Map<String, Object> view() {
            return obj("id", id, "status", status, "cmdline", cmdline, "pid", pid, "exit_code", exitCode, "signal",
                    sig, "error", errText, "started_at", startedAt, "ended_at", endedAt, "duration_ms", durationMs,
                    "stdout_bytes", dropped.get("stdout") + out.get("stdout").length,
                    "stderr_bytes", dropped.get("stderr") + out.get("stderr").length);
        }
    }

    /** A canned answer: JSON, or text with a content type. */
    record Resp(int status, Object json, String text, String contentType, Map<String, String> headers) {
        static Resp json(int status, Object json) {
            return new Resp(status, json, null, null, Map.of());
        }

        static Resp text(int status, String contentType, String text) {
            return new Resp(status, null, text, contentType, Map.of());
        }

        Resp header(String k, String v) {
            Map<String, String> h = new HashMap<>(headers);
            h.put(k, v);
            return new Resp(status, json, text, contentType, h);
        }
    }

    /**
     * A one-off answer placed in front of the routes: a dropped connection, a proxy's page, a rate limit, a billing
     * gate, a slow answer.
     */
    static final class Injection {
        String method;
        Pattern path;
        int times = 1;
        Resp respond;
        boolean drop;
        boolean dropAfter;
        Resp replaceAfter;
        long delayMs;

        static Injection on(String method, String pathRegex) {
            Injection i = new Injection();
            i.method = method;
            i.path = pathRegex == null ? null : Pattern.compile(pathRegex);
            return i;
        }

        Injection times(int n) {
            times = n;
            return this;
        }

        Injection respond(Resp r) {
            respond = r;
            return this;
        }

        Injection drop() {
            drop = true;
            return this;
        }

        Injection dropAfter() {
            dropAfter = true;
            return this;
        }

        Injection replaceAfter(Resp r) {
            replaceAfter = r;
            return this;
        }

        Injection delay(long ms) {
            delayMs = ms;
            return this;
        }
    }

    record Seen(String method, String path, Map<String, String> query, Headers headers, JsonNode body, byte[] raw) {
        String header(String name) {
            String v = headers.getFirst(name);
            return v == null ? "" : v;
        }
    }

    private final HttpServer srv;
    private final ExecutorService pool;

    final Map<String, Account> accounts = new HashMap<>(Map.of(
            KEY_OK, new Account("proj-a", true, List.of("sandbox:*")),
            KEY_OTHER, new Account("proj-b", true, List.of("sandbox:*")),
            KEY_STAR, new Account("proj-a", true, List.of("*")),
            KEY_CLOSED, new Account("proj-c", false, List.of("sandbox:*"))));
    final Map<String, Account> tokens = new HashMap<>(Map.of(SESSION_TOKEN, new Account("proj-a", true, List.of())));
    final List<Map<String, Object>> templates = new ArrayList<>(List.of(obj("id",
            "11111111-1111-4111-8111-111111111111", "name", "ubuntu-node", "vcpus", 1, "memory_mb", 1024, "disk_gb", 4)));
    final Map<String, Row> rows = new LinkedHashMap<>();
    final Map<String, Workflow> workflows = new HashMap<>();
    final Map<String, ExecRun> runs = new HashMap<>();
    final Map<String, ExecRun> startRuns = new HashMap<>();
    final List<Seen> seen = new ArrayList<>();
    final List<Injection> injections = new ArrayList<>();
    boolean spendCaps;
    // how many reads each next request of its kind answers 202 (or stays running) for
    int pendingCreate;
    int pendingDelete;
    int pendingDnsAdd;
    int pendingDnsRemove;
    int pendingTemplates;
    int pendingList;
    int pendingGet;
    int pendingTermOpen;
    int pendingTermClose;
    int pendingExtend;
    int pendingState;
    Ans nextCreateFailure;
    Ans nextTerminalFailure;
    final List<List<ExecStep>> execPlans = new ArrayList<>();
    final List<List<ExecStep>> startPlans = new ArrayList<>();
    final List<List<CommandStep>> commandScripts = new ArrayList<>();
    int runsStarted;
    int commandsStarted;
    int nextNameId = 5243;
    final List<String> passwords = new ArrayList<>();
    boolean cannotSuspend;
    boolean resumeUnavailable;
    final Map<String, Map<String, byte[]>> files = new HashMap<>();
    final Map<String, String> fileModes = new HashMap<>();
    int fileReadMax = 8 << 20;
    boolean unknownSize;
    final Map<String, FCommand> commands = new LinkedHashMap<>();
    int maxOutputBytes = 1 << 20;
    int keepBytes = 1 << 20;
    // snapshots, forks and egress rules (false: an API from before them, whose views carry no egress)
    boolean egressRules = true;
    final Map<String, FSnapshot> snapshots = new LinkedHashMap<>();
    int snapshotLimit = 10; // the sandbox service's max_snapshots_per_project
    int pendingSnapshot;
    int pendingSnapshotDelete;
    int pendingSnapshotList;
    int pendingFork;
    int pendingEgressLog;
    Ans nextSnapshotFailure;
    Ans nextForkFailure;
    final Map<String, List<LogRecord>> egressLogs = new HashMap<>();
    int egressScan = 3000; // the records one read scans at most (3 pages of 1000)
    // a create's size and network, the resize and the audit log (false: an API from before them)
    boolean sizes = true;
    boolean resizeOffered = true;
    int pendingResize;
    int pendingAuditLog;
    // a change of egress rules and volumes at create (false: the platform cannot do them yet)
    boolean egressChangeOffered = true;
    boolean volumesOffered = true;
    int pendingEgress;
    int connectionsClosed;
    /** Each sandbox's audit log: records' own texts, or withheld records (maps), with their seq and kind. */
    final Map<String, List<AuditRecord>> auditLogs = new HashMap<>();
    int auditScan = 3000;
    /** The audit log every sandbox a create makes starts with: records' texts, or withheld records (maps). */
    List<Object> auditSeed = List.of();
    // a sandbox's lifecycle, the limits, ended sandboxes, template builds, secrets, SSH and the sessions through the
    // platform (27 Nov 2026): how many reads the next change of each kind stays running for, and how it ends
    int pendingLifecycle;
    int pendingSecrets;
    int pendingSsh;
    int pendingBuild;
    int pendingTemplateDelete;
    int pendingLifecycleRead;
    int pendingLimits;
    int pendingSshRead;
    Ans nextLifecycleFailure;
    Ans nextSecretsFailure;
    Ans nextSshFailure;
    Ans nextBuildFailure;
    boolean idlePauseChangeable = true;
    /** The account's limits as the identity service has them. */
    Map<String, Integer> limitsOf = new LinkedHashMap<>(Map.of("sandboxes", 10, "vcpus", 16, "memory_mb", 32768,
            "disk_gb", 100));
    final Map<String, EndedRow> ended = new LinkedHashMap<>();
    final Map<String, FBuild> builds = new LinkedHashMap<>();
    final Map<String, FTemplate> privateTemplates = new LinkedHashMap<>();
    /** A read of a running build finishes it (done): for the README's loop, which reads until the build has ended. */
    boolean finishBuildsOnRead;
    /** Whether the platform offers sessions through its websocket: terminals for any sandbox, and SSH. */
    boolean streams;
    /** How many 202s the next session opens answer before one is ready. */
    int pendingSessions;
    /** The one-time tokens handed out, in order, and the sessions still open. */
    final List<String> sessionTokens = new ArrayList<>();
    final List<OpenSession> openSessions = new ArrayList<>();
    // a sandbox's lifetime and the account's free sandbox (the API of 1 Dec 2026)
    /** The platform's SANDBOX_MAX_LIFETIME_DAYS: 30 (unset) to 365, or 0 for no cap, which offers no end to a card. */
    int maxLifetimeDays = 30;
    /** The projects whose account has no card: 30 days at most, never no end, and a create is its free sandbox. */
    final Set<String> noCard = new HashSet<>();
    /** false: an API from before 1 Dec 2026, which takes neither timeout_s 0 nor free, and whose limits say neither. */
    boolean lifetimes = true;
    /** The next create or extend that asks for no end ends 503 no_end_unavailable (the service gave it an end). */
    boolean noEndUnavailable;
    /** Whether requests come signed by the redu MCP: only then is a free create made. */
    boolean viaMcp;
    /** A project's refusal of its free tier (a trial ended, a suspension), or none. */
    final Map<String, Ans> freeRefusals = new HashMap<>();
    /** The seconds a project's free sandboxes counted this calendar month. */
    final Map<String, Double> freeSeconds = new HashMap<>();
    /** A project's free create under way (sandbox_free_claims): its workflow id, until its request ends. */
    final Map<String, String> freeCreating = new HashMap<>();

    FakeRedu() throws IOException {
        srv = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-redu");
            t.setDaemon(true);
            return t;
        });
        srv.setExecutor(pool);
        srv.createContext("/", this::handle);
        srv.start();
    }

    String url() {
        return "http://" + srv.getAddress().getHostString() + ":" + srv.getAddress().getPort();
    }

    @Override
    public void close() {
        srv.stop(0);
        pool.shutdownNow();
    }

    /** Changes the fake's state under its lock. */
    synchronized void edit(Consumer<FakeRedu> fn) {
        fn.accept(this);
    }

    synchronized void inject(Injection i) {
        injections.add(i);
    }

    synchronized FSandbox addSandbox(String project, Consumer<FSandbox> edit) {
        return addSandboxLocked(project, edit);
    }

    private FSandbox addSandboxLocked(String project, Consumer<FSandbox> edit) {
        FSandbox sb = new FSandbox();
        if (edit != null) {
            edit.accept(sb);
        }
        Row r = new Row();
        r.sb = sb;
        r.project = project;
        rows.put(sb.id, r);
        return sb;
    }

    synchronized List<Seen> requestsTo(String method, String pathRegex) {
        Pattern p = Pattern.compile(pathRegex);
        List<Seen> out = new ArrayList<>();
        for (Seen s : seen) {
            if (s.method().equals(method) && p.matcher(s.path()).find()) {
                out.add(s);
            }
        }
        return out;
    }

    synchronized Seen last() {
        return seen.get(seen.size() - 1);
    }

    synchronized int seenCount() {
        return seen.size();
    }

    synchronized Row row(String id) {
        return rows.get(id);
    }

    synchronized FSnapshot addSnapshot(String project, Consumer<FSnapshot> edit) {
        FSnapshot s = new FSnapshot();
        s.project = project;
        s.template = "ubuntu-node";
        s.vcpus = 1;
        s.memoryMb = 1024;
        s.diskGb = 4;
        if (edit != null) {
            edit.accept(s);
        }
        snapshots.put(s.id, s);
        return s;
    }

    synchronized FSnapshot snapshot(String id) {
        return snapshots.get(id);
    }

    /** Appends records to a sandbox's event log: each a connection event, or null for a record of another kind. */
    @SafeVarargs
    final synchronized void log(String sandboxId, Map<String, Object>... events) {
        List<LogRecord> l = egressLogs.computeIfAbsent(sandboxId, k -> new ArrayList<>());
        for (Map<String, Object> e : events) {
            long seq = l.isEmpty() ? 1 : l.get(l.size() - 1).seq() + 1;
            if (e != null) {
                e.put("seq", seq);
            }
            l.add(new LogRecord(seq, e));
        }
    }

    /**
     * Appends records to a sandbox's audit log, in order: each a record's own text, as the sandbox service wrote it, or
     * a map, a record withheld in its place.
     */
    synchronized void audit(String sandboxId, List<Object> records) {
        auditLocked(sandboxId, records);
    }

    @SuppressWarnings("unchecked")
    private void auditLocked(String sandboxId, List<Object> records) {
        List<AuditRecord> l = auditLogs.computeIfAbsent(sandboxId, k -> new ArrayList<>());
        for (Object r : records) {
            if (r instanceof Map) {
                Map<String, Object> w = (Map<String, Object>) r;
                l.add(new AuditRecord(((Number) w.get("seq")).longValue(), (String) w.get("kind"), null, w));
            } else {
                String t = (String) r;
                java.util.regex.Matcher seq = Pattern.compile("^\\{\"seq\": (\\d+)").matcher(t);
                java.util.regex.Matcher kind = Pattern.compile("\"kind\": \"([^\"]*)\"").matcher(t);
                if (!seq.find()) {
                    throw new IllegalArgumentException("a record starts with its seq");
                }
                l.add(new AuditRecord(Long.parseLong(seq.group(1)), kind.find() ? kind.group(1) : null, t, null));
            }
        }
    }

    synchronized void putFile(String sandboxId, String path, byte[] data) {
        files.computeIfAbsent(sandboxId, k -> new HashMap<>()).put(path, data);
    }

    synchronized byte[] fileOf(String sandboxId, String path) {
        Map<String, byte[]> f = files.get(sandboxId);
        return f == null ? null : f.get(path);
    }

    // ------------------------------------------------------------------------------------------------------------
    // plumbing

    static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    final class Ctx {
        final HttpExchange ex;
        Account who;
        JsonNode body;
        String idemKey = "";
        boolean dropAfter;
        Resp replaceAfter;
        Map<String, String> query;
        byte[] raw;

        Ctx(HttpExchange ex) {
            this.ex = ex;
        }

        void send(int status, Object v) {
            if (dropAfter) {
                ex.close();
                return;
            }
            if (replaceAfter != null) {
                writeResp(ex, replaceAfter);
                return;
            }
            if (v == null) {
                write(ex, status, null, null);
                return;
            }
            if (v instanceof byte[]) {
                write(ex, status, (byte[]) v, "application/octet-stream");
                return;
            }
            write(ex, status, json(v), "application/json; charset=utf-8");
        }

        /** {error: {code, message, hint?}}. */
        void answer(Ans a) {
            Map<String, Object> e = obj("code", a.code(), "message", a.message());
            if (a.hint() != null && !a.hint().isEmpty()) {
                e.put("hint", a.hint());
            }
            if (a.extra() != null) {
                e.putAll(a.extra());
            }
            send(a.status(), obj("error", e));
        }

        /** A zod issue is validation_error, with every issue in details. */
        void validationError(String message, Object... path) {
            send(400, obj("error", obj("code", "validation_error", "message", message, "details",
                    List.of(obj("code", "custom", "message", message, "path", Arrays.asList(path))))));
        }
    }

    static byte[] json(Object v) {
        try {
            return M.writeValueAsBytes(v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void write(HttpExchange ex, int status, byte[] body, String ct) {
        try {
            if (ct != null) {
                ex.getResponseHeaders().set("Content-Type", ct);
            }
            if (body == null || body.length == 0) {
                ex.sendResponseHeaders(status, -1);
            } else {
                ex.sendResponseHeaders(status, body.length);
                try (OutputStream o = ex.getResponseBody()) {
                    o.write(body);
                }
            }
        } catch (IOException ignored) {
            // the client went away
        } finally {
            ex.close();
        }
    }

    static void writeResp(HttpExchange ex, Resp r) {
        r.headers().forEach((k, v) -> ex.getResponseHeaders().set(k, v));
        if (r.json() != null) {
            write(ex, r.status(), json(r.json()), "application/json; charset=utf-8");
            return;
        }
        write(ex, r.status(), r.text() == null ? null : r.text().getBytes(StandardCharsets.UTF_8),
                r.contentType() == null ? "text/html" : r.contentType());
    }

    static Map<String, String> parseQuery(String raw) {
        Map<String, String> q = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return q;
        }
        for (String part : raw.split("&")) {
            int i = part.indexOf('=');
            String k = i < 0 ? part : part.substring(0, i);
            String v = i < 0 ? "" : part.substring(i + 1);
            q.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return q;
    }

    private void handle(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readAllBytes();
        String ctype = ex.getRequestHeaders().getFirst("Content-Type");
        boolean octet = ctype != null && ctype.toLowerCase().startsWith("application/octet-stream");
        JsonNode body = null;
        boolean badJson = false;
        if (raw.length > 0 && !octet) {
            try {
                body = M.readTree(raw);
            } catch (IOException e) {
                badJson = true;
            }
        }
        String path = ex.getRequestURI().getRawPath();
        Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());
        String method = ex.getRequestMethod();
        Injection inj = null;
        synchronized (this) {
            Headers h = new Headers();
            h.putAll(ex.getRequestHeaders());
            seen.add(new Seen(method, path, query, h, body, raw));
            for (Injection i : injections) {
                if ((i.method == null || i.method.equals(method)) && (i.path == null || i.path.matcher(path).find())
                        && i.times > 0) {
                    inj = i;
                    i.times--;
                    break;
                }
            }
        }
        Ctx c = new Ctx(ex);
        c.body = body;
        c.query = query;
        c.raw = raw;
        if (inj != null) {
            if (inj.delayMs > 0) {
                try {
                    Thread.sleep(inj.delayMs);
                } catch (InterruptedException e) {
                    ex.close();
                    return;
                }
            }
            if (inj.drop) {
                ex.close(); // no headers sent: the connection is closed with no answer
                return;
            }
            if (inj.respond != null) {
                writeResp(ex, inj.respond);
                return;
            }
            c.dropAfter = inj.dropAfter;
            c.replaceAfter = inj.replaceAfter;
        }
        synchronized (this) {
            try {
                route(c, method, path, badJson);
            } catch (RuntimeException e) {
                write(ex, 500, json(obj("error", obj("code", "fake_bug", "message", String.valueOf(e)))),
                        "application/json");
            }
        }
    }

    private void route(Ctx c, String method, String path, boolean badJson) {
        if (badJson) { // the API body error handler
            c.send(400, obj("error", obj("code", "bad_json", "message", "The request body is not valid JSON.")));
            return;
        }
        // auth, as the API mounts it: apiAuth (x-api-key, else "Authorization: Bearer <64 hex>"), then the scope check,
        // then each route's own check
        String key = c.ex.getRequestHeaders().getFirst("X-Api-Key");
        String auth = c.ex.getRequestHeaders().getFirst("Authorization");
        String bearer = "";
        if (auth != null && auth.toLowerCase().startsWith("bearer ")) {
            bearer = auth.substring(7).trim();
        }
        if ((key == null || key.isEmpty()) && HEX64.matcher(bearer).matches()) {
            key = bearer;
        }
        if (path.equals("/v1/capabilities") && method.equals("GET")) {
            Account who = key == null ? null : accounts.get(key);
            Map<String, Object> sb = obj("enabled", false);
            if (who != null && who.allowed()) {
                sb = obj("enabled", true, "routes", List.of("GET /v1/sandboxes"));
            }
            c.send(200, obj("service", "redu.cloud", "base_url", "/v1", "sandboxes", sb));
            return;
        }
        if (key != null && !key.isEmpty()) {
            c.who = accounts.get(key);
            if (c.who == null) {
                // res.status(401).json({ error: "Invalid API Key" }): a bare string
                c.send(401, obj("error", "Invalid API Key"));
                return;
            }
            if (!c.who.scopes().contains("sandbox:*")) {
                c.send(403, obj("error", obj("code", "insufficient_scope", "message",
                        "This API key lacks the 'sandbox:list' scope required for this request.", "required_scope",
                        "sandbox:list", "granted_scopes", c.who.scopes(), "hint",
                        "Sandboxes need a key granted 'sandbox:list' or 'sandbox:*': a full-access '*' key does not include them.")));
                return;
            }
        } else {
            c.who = tokens.get(bearer);
            if (c.who == null) {
                // a refused session token: a plain-text 403 from the auth layer
                write(c.ex, 403, "Access denied".getBytes(StandardCharsets.UTF_8), "text/plain");
                return;
            }
        }
        if (!path.startsWith("/v1/sandboxes")) {
            c.send(404, obj("error", obj("code", "not_found", "message", "Not found")));
            return;
        }
        // every sandbox route, after the token check
        if (!c.who.allowed()) {
            c.send(403, obj("error", obj("code", "sandboxes_not_available", "message",
                    "Sandboxes are not available for this account yet.")));
            return;
        }
        String k = c.ex.getRequestHeaders().getFirst("Idempotency-Key");
        c.idemKey = k == null ? "" : k;
        String rest = path.substring("/v1/sandboxes".length());
        List<String> parts = new ArrayList<>();
        for (String p : rest.split("/")) {
            if (!p.isEmpty()) {
                parts.add(URLDecoder.decode(p.replace("+", "%2B"), StandardCharsets.UTF_8));
            }
        }
        int n = parts.size();
        String p0 = n > 0 ? parts.get(0) : "";
        String p1 = n > 1 ? parts.get(1) : "";
        // in its order
        if (method.equals("GET") && n == 1 && p0.equals("templates")) {
            getTemplates(c);
        } else if (method.equals("GET") && n == 1 && p0.equals("limits")) {
            getLimits(c);
        } else if (method.equals("POST") && n == 2 && p0.equals("templates") && p1.equals("builds")) {
            postBuild(c);
        } else if (method.equals("GET") && n == 2 && p0.equals("templates") && p1.equals("builds")) {
            getBuilds(c);
        } else if (method.equals("GET") && n == 3 && p0.equals("templates") && p1.equals("builds")) {
            getBuild(c, parts.get(2));
        } else if (method.equals("DELETE") && n == 3 && p0.equals("templates") && p1.equals("builds")) {
            deleteBuild(c, parts.get(2));
        } else if (method.equals("DELETE") && n == 2 && p0.equals("templates")) {
            deletePrivateTemplate(c, p1);
        } else if (method.equals("GET") && n == 1 && p0.equals("snapshots")) {
            listSnapshotsRoute(c);
        } else if (method.equals("GET") && n == 2 && p0.equals("snapshots")) {
            getSnapshotRoute(c, p1);
        } else if (method.equals("DELETE") && n == 2 && p0.equals("snapshots")) {
            deleteSnapshotRoute(c, p1);
        } else if (method.equals("GET") && n == 2 && p0.equals("requests")) {
            getRequest(c, p1);
        } else if (method.equals("GET") && n == 2 && p1.equals("lifecycle")) {
            getLifecycle(c, p0);
        } else if (method.equals("PUT") && n == 2 && p1.equals("lifecycle")) {
            putLifecycle(c, p0);
        } else if ((method.equals("PUT") || method.equals("DELETE")) && n == 2 && p1.equals("secrets")) {
            changeSecrets(c, p0, method);
        } else if (method.equals("GET") && n == 2 && p1.equals("ssh")) {
            getSsh(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("ssh")) {
            postSsh(c, p0);
        } else if ((method.equals("POST") || method.equals("DELETE")) && n == 3 && p1.equals("ssh")
                && parts.get(2).equals("keys")) {
            changeSshKeys(c, p0, method);
        } else if (method.equals("GET") && n == 0) {
            getList(c);
        } else if (method.equals("POST") && n == 0) {
            postCreate(c);
        } else if (method.equals("GET") && n == 1) {
            getOne(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("exec")) {
            postExec(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("fork")) {
            postFork(c, p0);
        } else if (method.equals("GET") && n == 3 && p1.equals("egress") && parts.get(2).equals("log")) {
            getEgressLog(c, p0);
        } else if (method.equals("GET") && n == 2 && p1.equals("audit")) {
            getAuditLog(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("resize")) {
            postResize(c, p0);
        } else if (method.equals("PUT") && n == 2 && p1.equals("egress")) {
            putEgress(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("snapshots")) {
            postSnapshot(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("dns")) {
            postDns(c, p0);
        } else if (method.equals("DELETE") && n == 3 && p1.equals("dns")) {
            deleteDns(c, p0, parts.get(2));
        } else if (method.equals("POST") && n == 2 && p1.equals("terminal")) {
            postTerminal(c, p0);
        } else if (method.equals("DELETE") && n == 2 && p1.equals("terminal")) {
            deleteTerminal(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("extend")) {
            postExtend(c, p0);
        } else if (method.equals("POST") && n == 2 && Set.of("pause", "resume", "suspend").contains(p1)) {
            postState(c, p0, p1);
        } else if (method.equals("GET") && n == 2 && p1.equals("files")) {
            getFile(c, p0);
        } else if (method.equals("PUT") && n == 2 && p1.equals("files")) {
            putFileRoute(c, p0);
        } else if (method.equals("POST") && n == 2 && p1.equals("commands")) {
            postCommand(c, p0);
        } else if (method.equals("GET") && n == 2 && p1.equals("commands")) {
            listCommands(c, p0);
        } else if (method.equals("GET") && n == 3 && p1.equals("commands")) {
            getCommand(c, p0, parts.get(2));
        } else if (method.equals("DELETE") && n == 3 && p1.equals("commands")) {
            deleteCommand(c, p0, parts.get(2));
        } else if (method.equals("DELETE") && n == 1) {
            deleteOne(c, p0);
        } else {
            c.send(404, obj("error", obj("code", "not_found", "message", "Not found")));
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // routes

    static Map<String, Object> pendingBody(String wf, String shows) {
        return obj("status", "pending", "workflow_id", wf, "message", "Still running. " + shows);
    }

    static Map<String, Object> execPendingBody(String wf) {
        return obj("status", "pending", "workflow_id", wf, "message", "No result yet. " + EXEC_RERUN);
    }

    static String requestPath(String wf) {
        return "/v1/sandboxes/requests/" + wf;
    }

    private Row liveRow(String id, String project) {
        Row r = rows.get(id);
        return r != null && r.project.equals(project) && !r.deleted ? r : null;
    }

    private boolean badId(Ctx c, String id) {
        if (!UUID_RE.matcher(id).matches()) {
            c.validationError("A sandbox id is a UUID (see GET /v1/sandboxes)", "id");
            return true;
        }
        return false;
    }

    private static List<String> unknownKeys(JsonNode b, String... known) {
        List<String> out = new ArrayList<>();
        Set<String> k = Set.of(known);
        b.fieldNames().forEachRemaining(f -> {
            if (!k.contains(f)) {
                out.add("'" + f + "'");
            }
        });
        return out;
    }

    private boolean emptyBodyOrRefuse(Ctx c) {
        // no field allowed
        if (c.body == null || (c.body.isObject() && c.body.size() == 0)) {
            return true;
        }
        c.validationError("Unrecognized key(s) in object");
        return false;
    }

    static Map<String, Object> templatePrice(int vcpus, int memoryMb) {
        long mem = (12000L * memoryMb) / 1024;
        // and storage (GBP 0.07 per GB-month) for its memory while paused or suspended
        double stored = Math.round(0.07 * memoryMb / 1024 * 1e6) / 1e6;
        return obj("currency", "GBP", "cpu_per_vcpu_hour_busy", 0.038, "memory_per_gb_hour", 0.012,
                "included_disk_gb", 10, "idle_per_hour", mem / 1e6, "busy_per_hour", (38000L * vcpus + mem) / 1e6,
                "storage_per_gb_month", 0.07, "paused_or_suspended_per_hour", Math.round(stored / 730 * 1e6) / 1e6,
                "paused_or_suspended_per_month", stored);
    }

    private void getTemplates(Ctx c) {
        if (pendingTemplates > 0) {
            pendingTemplates--;
            c.send(202, pendingBody("sandbox-templates-" + c.who.project() + "-" + UUID.randomUUID(),
                    "Ask again in a moment."));
            return;
        }
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> t : templates) {
            Map<String, Object> x = new LinkedHashMap<>(t);
            if (spendCaps) {
                x.put("price", templatePrice((Integer) t.get("vcpus"), (Integer) t.get("memory_mb")));
            }
            out.add(x);
        }
        c.send(200, obj("templates", out));
    }

    private void getList(Ctx c) {
        // state live (the default) or ended; limit and cursor with state=ended only
        String state = c.query.getOrDefault("state", "live");
        if (!state.equals("live") && !state.equals("ended")) {
            c.validationError("state is live (the default) or ended", "state");
            return;
        }
        if (!state.equals("ended") && (c.query.containsKey("limit") || c.query.containsKey("cursor"))) {
            c.validationError("limit and cursor page through ended sandboxes: send them with state=ended", "state");
            return;
        }
        if (state.equals("ended")) {
            listEnded(c);
            return;
        }
        if (pendingList > 0) {
            pendingList--;
            c.send(202, pendingBody("sandbox-list-" + c.who.project() + "-" + UUID.randomUUID(),
                    "Ask again in a moment."));
            return;
        }
        List<Object> out = new ArrayList<>();
        for (Row r : rows.values()) {
            if (r.project.equals(c.who.project()) && !r.deleted) {
                out.add(r.sb.view());
            }
        }
        c.send(200, obj("sandboxes", out));
    }

    private void getOne(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        String state = c.query.getOrDefault("state", "live");
        if (!state.equals("live") && !state.equals("ended")) {
            c.validationError("state is live (the default) or ended", "state");
            return;
        }
        if (state.equals("ended")) {
            EndedRow e = ended.get(id);
            if (e == null || !e.project().equals(c.who.project())) {
                c.answer(ENDED_NOT_FOUND);
                return;
            }
            c.send(200, e.view());
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (pendingGet > 0) {
            pendingGet--;
            c.send(202, pendingBody("sandbox-get-" + id + "-" + UUID.randomUUID(), "Ask again in a moment."));
            return;
        }
        c.send(200, r.sb.view());
    }

    private void postCreate(Ctx c) {
        JsonNode b = c.body;
        if (b == null || !b.isObject()) {
            c.validationError("Expected object, received undefined");
            return;
        }
        List<String> known = new ArrayList<>(List.of("template", "name", "timeout_s", "env", "public", "idle_pause_s",
                "secrets"));
        if (lifetimes) {
            known.add("free");
        }
        if (spendCaps) {
            known.add("max_spend");
        }
        if (egressRules) {
            known.add("snapshot");
            known.add("egress");
        }
        if (sizes) {
            known.addAll(List.of("vcpus", "memory_mb", "disk_gb", "network_id", "volumes"));
        }
        List<String> u = unknownKeys(b, known.toArray(new String[0]));
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        if (egressRules && b.has("template") == b.has("snapshot")) {
            c.validationError("Give exactly one of template (see GET /v1/sandboxes/templates) or snapshot "
                    + "(see GET /v1/sandboxes/snapshots)");
            return;
        }
        String snapshotId = b.path("snapshot").asText("");
        if (b.has("snapshot") && !UUID_RE.matcher(snapshotId).matches()) {
            c.validationError("snapshot is a snapshot id (see GET /v1/sandboxes/snapshots)", "snapshot");
            return;
        }
        String tmpl = b.path("template").asText("");
        if (!b.has("snapshot") && tmpl.isBlank()) {
            c.validationError("Required", "template");
            return;
        }
        // a create's size and network (bounds)
        if (b.has("vcpus") && (!b.get("vcpus").isIntegralNumber() || b.get("vcpus").asInt() < 1 || b.get("vcpus").asInt() > 4)) {
            c.validationError("vcpus is 1 to 4", "vcpus");
            return;
        }
        if (b.has("memory_mb") && (!b.get("memory_mb").isIntegralNumber()
                || !List.of(1024, 2048, 4096, 8192).contains(b.get("memory_mb").asInt()))) {
            c.validationError("memory_mb is one of 1024, 2048, 4096, 8192", "memory_mb");
            return;
        }
        // idle_pause_s and the secrets list (1 to 16 at create, each name once, not in env)
        if (b.has("idle_pause_s") && !idlePauseOk(b.get("idle_pause_s"))) {
            c.validationError(IDLE_PAUSE_TEXT, "idle_pause_s");
            return;
        }
        List<Map<String, Object>> secretViews = null;
        if (b.has("secrets")) {
            SecretsCheck v = checkSecrets(b.get("secrets"), false);
            if (v.message() != null) {
                c.validationError(v.message(), at(new String[] {"secrets"}, v.path().toArray()));
                return;
            }
            for (int i = 0; i < v.secrets().size(); i++) {
                if (b.path("env").has((String) v.secrets().get(i).get("name"))) {
                    c.validationError("A secret's name is its own env variable: leave it out of env", "secrets", i, "name");
                    return;
                }
            }
            secretViews = v.secrets();
        }
        final List<Map<String, Object>> secrets = secretViews;
        if (b.has("disk_gb") && (!b.get("disk_gb").isIntegralNumber() || b.get("disk_gb").asInt() < 1 || b.get("disk_gb").asInt() > 10)) {
            c.validationError("disk_gb is 1 to 10", "disk_gb");
            return;
        }
        if (b.has("network_id") && !UUID_RE.matcher(b.path("network_id").asText("")).matches()) {
            c.validationError("network_id is the id of one of your private networks (see GET /v1/private_networks)",
                    "network_id");
            return;
        }
        if (b.has("snapshot") && (b.has("vcpus") || b.has("memory_mb") || b.has("disk_gb"))) {
            c.validationError("A sandbox made from a snapshot has the snapshot's size: leave out vcpus, memory_mb and "
                    + "disk_gb", "snapshot");
            return;
        }
        if (b.path("public").asBoolean(false) && b.has("network_id")) {
            c.validationError("Give public or network_id, not both: public puts the sandbox on your default network, "
                    + "where your machines are", "network_id");
            return;
        }
        List<Map<String, Object>> vols = null;
        if (b.has("volumes")) {
            vols = volumeRequests(c, b);
            if (vols == null) {
                return;
            }
        }
        final List<Map<String, Object>> volumes = vols;
        JsonNode egress = null;
        if (b.has("egress")) {
            egress = egressPolicy(c, b.get("egress"), false);
            if (egress == null) {
                return;
            }
        }
        final JsonNode policy = egress;
        if (b.has("timeout_s")) {
            String issue = lifetimeIssue(b.get("timeout_s"), true);
            if (issue != null) {
                c.validationError(issue, "timeout_s");
                return;
            }
            // no end is not given to a sandbox with volumes
            if (lifetimes && b.get("timeout_s").asLong() == 0 && b.path("volumes").size() > 0) {
                c.validationError(NO_END_WITH_VOLUMES_TEXT, "timeout_s");
                return;
            }
        }
        if (lifetimes && b.has("free") && !b.get("free").isBoolean()) {
            c.validationError("Expected boolean", "free");
            return;
        }
        if (spendCaps && b.has("max_spend")) {
            JsonNode ms = b.get("max_spend");
            if (!ms.isNumber()) {
                c.validationError("Expected number", "max_spend");
                return;
            }
            if (ms.asDouble() < 0.1) {
                c.validationError("A spend cap is at least GBP 0.10", "max_spend");
                return;
            }
            if (ms.asDouble() > 1000) {
                c.validationError("A spend cap is at most GBP 1000", "max_spend");
                return;
            }
        }
        String project = c.who.project();
        // a create that is the free sandbox ("free": true, or any
        // create of an account with no card that does not say "free": false) meets the free sandbox's own gate, in this
        // order, in place of the billing gates
        boolean wantsFree = lifetimes
                && (b.path("free").asBoolean(false) || (!b.has("free") && noCard.contains(project)));
        if (wantsFree) {
            String holder = freeCreating.get(project);
            String live = liveFreeSandbox(project);
            double used = freeSeconds.getOrDefault(project, 0.0);
            Ans refusal = freeRefusals.containsKey(project) ? freeRefusals.get(project)
                    : freeOptionsProblem(b) ? FREE_OPTIONS
                    : !viaMcp ? FREE_MCP_ONLY
                    : holder != null ? freeCreatingAnswer(holder)
                    : live != null ? freeExists(live)
                    : used >= FREE_SECONDS ? freeHoursUsed(used)
                    : null;
            if (refusal != null) {
                c.answer(refusal);
                return;
            }
        }
        final boolean isFree = wantsFree;
        // its lifetime for this caller; nothing is started on a refusal
        long secs = b.has("timeout_s") ? b.get("timeout_s").asLong() : 3600;
        if (lifetimeRefused(c, policyOf(project, isFree), secs, b.path("volumes").size() > 0)) {
            return;
        }
        Ans noEndFailure = null;
        if (secs == 0 && noEndUnavailable) { // the service answered it with an end: deleted, never told as no end
            noEndUnavailable = false;
            noEndFailure = NO_END_UNAVAILABLE;
        }
        // a create from a snapshot reads its live row first, available only, and is recorded
        // with the snapshot's template
        if (b.has("snapshot")) {
            FSnapshot snap = snapshots.get(snapshotId);
            if (snap == null || !snap.project.equals(c.who.project())) {
                c.answer(SNAPSHOT_NOT_FOUND);
                return;
            }
            if (!snap.status.equals("available")) {
                c.answer(SNAPSHOT_UNAVAILABLE);
                return;
            }
            tmpl = snap.template;
        }
        Map<String, Object> template = null;
        for (Map<String, Object> t : templates) {
            if (tmpl.equals(t.get("name")) || tmpl.equals(t.get("id"))) {
                template = t;
            }
        }
        final Map<String, Object> tpl = template;
        final String tmplName = tmpl;
        String wf = "sandbox-create-" + UUID.randomUUID();
        Consumer<FSandbox> fill = s -> {
            if (b.path("name").isTextual()) {
                s.name = b.get("name").asText();
            }
            s.template = tpl != null ? (String) tpl.get("name") : tmplName;
            s.isPublic = b.path("public").asBoolean(false);
            if (b.has("timeout_s")) {
                long t = b.get("timeout_s").asLong();
                s.expiresAt = t == 0 ? null : s.createdAt.plusSeconds(t); // 0: no end
            }
            if (spendCaps && b.has("max_spend")) {
                s.maxSpend = b.get("max_spend").asDouble();
                s.spend = 0.0;
            }
            if (b.has("snapshot")) {
                s.fromSnapshot = snapshotId;
            }
            if (tpl != null) {
                s.vcpus = b.has("vcpus") ? b.get("vcpus").asInt() : ((Number) tpl.get("vcpus")).intValue();
                s.memoryMb = b.has("memory_mb") ? b.get("memory_mb").asInt() : ((Number) tpl.get("memory_mb")).intValue();
                s.diskGb = Math.max(b.path("disk_gb").asInt(0), ((Number) tpl.get("disk_gb")).intValue());
            }
            if (b.has("network_id")) {
                s.networkId = b.get("network_id").asText().toLowerCase(java.util.Locale.ROOT);
            }
            if (volumes != null) {
                s.volumes = new ArrayList<>();
                for (Map<String, Object> v : volumes) {
                    s.volumes.add(obj("volume_id", v.get("id"), "mount_path", v.get("mount_path"), "status", "attached"));
                }
            }
            if (!b.has("snapshot")) { // the sandbox service's own resize range, set by the size it was made at
                s.resizeRange = obj("min_vcpus", 1, "max_vcpus", 4, "min_memory_mb", 256, "max_memory_mb",
                        Math.min(s.memoryMb * 4, 8192), "memory_step_mb", 2);
            }
            if (policy != null) {
                s.egress = policy;
                s.egressUpdatedAt = Instant.now().toString();
            }
            if (b.has("idle_pause_s")) {
                s.idlePauseS = b.get("idle_pause_s").asInt();
            }
            if (secrets != null) { // the values go to the sandbox, never into a read
                s.secrets = secrets;
            }
            if (isFree) { // the free sandbox's size, whatever the template's own
                s.free = true;
                s.vcpus = 1;
                s.memoryMb = 1024;
            }
        };
        // checked with the caller's token in the create's workflow: one answer for another account's network
        boolean networkOk = !b.has("network_id")
                || (project.equals("proj-a") && b.get("network_id").asText().equalsIgnoreCase(NETWORK_ID));
        // so are the volumes, after the network
        Ans volumeFailure = null;
        if (volumes != null) {
            List<Object> ids = volumes.stream().map(v -> v.get("id")).toList();
            if (!volumesOffered) {
                volumeFailure = VOLUMES_UNAVAILABLE;
            } else if (!project.equals("proj-a") || ids.contains(MISSING_VOLUME)) {
                volumeFailure = VOLUME_NOT_FOUND;
            } else if (ids.contains(BUSY_VOLUME)) {
                volumeFailure = VOLUME_IN_USE;
            }
        }
        if (pendingCreate > 0) {
            Workflow w = new Workflow();
            w.project = project;
            w.reads = pendingCreate;
            pendingCreate = 0;
            w.failure = nextCreateFailure;
            nextCreateFailure = null;
            if (w.failure == null && tpl == null) {
                w.failure = TEMPLATE_NOT_FOUND;
            }
            if (w.failure == null && !networkOk) {
                w.failure = NETWORK_NOT_FOUND;
            }
            if (w.failure == null) {
                w.failure = volumeFailure;
            }
            if (w.failure == null) {
                w.failure = noEndFailure;
            }
            if (w.failure == null) {
                w.onDone = () -> w.value = created(project, fill);
            }
            workflows.put(wf, w);
            if (isFree) { // the account's claim on its one free create, held while its request runs
                freeCreating.put(project, wf);
            }
            c.send(202, pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 201 with the sandbox once it is running, or why the create failed."));
            return;
        }
        if (tpl == null) {
            c.answer(TEMPLATE_NOT_FOUND);
            return;
        }
        if (!networkOk) {
            c.answer(NETWORK_NOT_FOUND);
            return;
        }
        if (volumeFailure != null) {
            c.answer(volumeFailure);
            return;
        }
        if (noEndFailure != null) {
            c.answer(noEndFailure);
            return;
        }
        if (nextCreateFailure != null) { // the create's workflow failed within the route's wait
            Ans f = nextCreateFailure;
            nextCreateFailure = null;
            c.answer(f);
            return;
        }
        c.send(201, created(project, fill));
    }

    /** A sandbox a create makes, with the audit log every such sandbox starts with. */
    private Map<String, Object> created(String project, Consumer<FSandbox> fill) {
        FSandbox sb = addSandboxLocked(project, fill);
        if (!auditSeed.isEmpty()) {
            auditLocked(sb.id, auditSeed);
        }
        return sb.view();
    }

    /**
     * A create's volumes, in short: 1 to 2, each {id, mount_path?, format?}
     * strict, an id once, no snapshot. The volumes with their mount paths (default /mnt/volumes/&lt;id&gt;), or null
     * after answering 400.
     */
    private List<Map<String, Object>> volumeRequests(Ctx c, JsonNode b) {
        JsonNode v = b.get("volumes");
        if (!v.isArray()) {
            c.validationError("Expected array, received " + v.getNodeType().toString().toLowerCase(), "volumes");
            return null;
        }
        if (v.isEmpty()) {
            c.validationError("volumes lists at least one volume, or is left out", "volumes");
            return null;
        }
        if (v.size() > 2) {
            c.validationError("At most 2 volumes", "volumes");
            return null;
        }
        if (b.has("snapshot")) {
            c.validationError("A sandbox made from a snapshot cannot be given volumes at its create: create it from a "
                    + "template", "volumes");
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < v.size(); i++) {
            JsonNode x = v.get(i);
            if (!x.isObject() || !unknownKeys(x, "id", "mount_path", "format").isEmpty()) {
                c.validationError("Unrecognized key(s) in object", "volumes", i);
                return null;
            }
            String id = x.path("id").asText("");
            if (!x.path("id").isTextual() || !UUID_RE.matcher(id).matches()) {
                c.validationError("Volume ID must be a valid UUID", "volumes", i, "id");
                return null;
            }
            if (x.has("mount_path") && (!x.get("mount_path").isTextual() || !x.get("mount_path").asText().startsWith("/"))) {
                c.validationError("mount_path is an absolute path", "volumes", i, "mount_path");
                return null;
            }
            if (x.has("format") && !x.get("format").isBoolean()) {
                c.validationError("Expected boolean", "volumes", i, "format");
                return null;
            }
            String lower = id.toLowerCase(java.util.Locale.ROOT);
            if (out.stream().anyMatch(o -> o.get("id").equals(lower))) {
                c.validationError("Each volume may be given once", "volumes", i, "id");
                return null;
            }
            out.add(obj("id", lower, "mount_path", x.has("mount_path") ? x.get("mount_path").asText() : "/mnt/volumes/" + lower));
        }
        return out;
    }

    /** A field's path: the policy's own prefix ("egress" at a create, none as a PUT's whole body), then the rest. */
    private static Object[] at(String[] prefix, Object... rest) {
        Object[] out = new Object[prefix.length + rest.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(rest, 0, out, prefix.length, rest.length);
        return out;
    }

    /** In the parts a client reaches: strict keys, the two actions, a rule's shape, ports. */
    private JsonNode egressPolicy(Ctx c, JsonNode e, boolean wholeBody) {
        String[] pre = wholeBody ? new String[0] : new String[] {"egress"};
        if (!e.isObject()) {
            c.validationError("Expected object, received " + e.getNodeType().toString().toLowerCase(), at(pre));
            return null;
        }
        List<String> u = unknownKeys(e, "default_action", "rules");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u), at(pre));
            return null;
        }
        String def = e.path("default_action").asText("");
        if (!def.equals("allow") && !def.equals("deny")) {
            c.validationError("default_action is \"allow\" or \"deny\": what happens to a connection no rule matches",
                    at(pre, "default_action"));
            return null;
        }
        ObjectNode out = M.createObjectNode().put("default_action", def);
        ArrayNode rules = out.putArray("rules");
        JsonNode rs = e.get("rules");
        if (rs == null) {
            return out;
        }
        if (!rs.isArray() || rs.size() > 32) {
            c.validationError("At most 32 rules", at(pre, "rules"));
            return null;
        }
        for (JsonNode r : rs) {
            ObjectNode n = egressRule(c, r, pre);
            if (n == null) {
                return null;
            }
            rules.add(n);
        }
        return out;
    }

    private ObjectNode egressRule(Ctx c, JsonNode r, String[] pre) {
        if (!r.isObject() || !unknownKeys(r, "action", "hosts", "cidrs", "ports").isEmpty()) {
            c.validationError("Unrecognized key(s) in object", at(pre, "rules"));
            return null;
        }
        String action = r.path("action").asText("");
        if (!action.equals("allow") && !action.equals("deny")) {
            c.validationError("A rule's action is \"allow\" or \"deny\"", at(pre, "rules", "action"));
            return null;
        }
        if (!r.has("hosts") && !r.has("cidrs") && !r.has("ports")) {
            c.validationError("A rule matches something: give hosts, cidrs or ports", at(pre, "rules"));
            return null;
        }
        if (r.has("hosts") && r.has("cidrs")) {
            c.validationError("A rule gives hosts or cidrs, not both: write two rules", at(pre, "rules"));
            return null;
        }
        ObjectNode n = M.createObjectNode().put("action", action);
        for (String f : List.of("hosts", "cidrs", "ports")) {
            JsonNode l = r.get(f);
            if (l == null) {
                continue;
            }
            if (!l.isArray() || l.isEmpty()) {
                c.validationError(f + ", when given, lists at least one", at(pre, "rules", f));
                return null;
            }
            java.util.LinkedHashSet<JsonNode> seen = new java.util.LinkedHashSet<>();
            for (JsonNode x : l) {
                JsonNode v = f.equals("ports") ? port(x) : f.equals("hosts") ? host(x) : cidr(x);
                if (v == null) {
                    c.validationError(x + " is not a valid entry of " + f, at(pre, "rules", f));
                    return null;
                }
                seen.add(v);
            }
            ArrayNode a = n.putArray(f);
            seen.forEach(a::add);
        }
        return n;
    }

    /** A name, lowercase and without a trailing dot: two labels at least, letters, digits and hyphens. */
    private static JsonNode host(JsonNode x) {
        String h = x.isTextual() ? x.asText().trim().toLowerCase().replaceAll("\\.$", "") : "";
        return h.matches("^(\\*\\.)?[a-z0-9-]{1,63}(\\.[a-z0-9-]{1,63})+$") ? M.getNodeFactory().textNode(h) : null;
    }

    /** An IPv4 network: a bare address is a /32. */
    private static JsonNode cidr(JsonNode x) {
        String v = x.isTextual() ? x.asText().trim() : "";
        if (!v.matches("^\\d{1,3}(\\.\\d{1,3}){3}(/\\d{1,2})?$")) {
            return null;
        }
        return M.getNodeFactory().textNode(v.contains("/") ? v : v + "/32");
    }

    static final Pattern PORT_RE = Pattern.compile("^\\s*(\\d{1,5})\\s*(?:-\\s*(\\d{1,5})\\s*)?$");

    /** A port: 1 to 65535, or a range "a-b" (a &lt;= b); "443" and "443-443" come out as 443. */
    private static JsonNode port(JsonNode x) {
        if (x.isIntegralNumber()) {
            int p = x.asInt();
            return p >= 1 && p <= 65535 ? M.getNodeFactory().numberNode(p) : null;
        }
        Matcher m = PORT_RE.matcher(x.isTextual() ? x.asText() : "");
        if (!m.matches()) {
            return null;
        }
        int lo = Integer.parseInt(m.group(1));
        int hi = m.group(2) == null ? lo : Integer.parseInt(m.group(2));
        if (lo < 1 || hi > 65535 || hi < lo) {
            return null;
        }
        return lo == hi ? M.getNodeFactory().numberNode(lo) : M.getNodeFactory().textNode(lo + "-" + hi);
    }

    static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String digest(String id, JsonNode b, long defaultTimeout) {
        ArrayNode a = M.createArrayNode();
        a.add(id);
        for (String f : List.of("argv", "command", "env", "cwd", "stdin")) {
            a.add(b.has(f) ? b.get(f) : M.nullNode());
        }
        a.add(b.has("timeout_ms") ? b.get("timeout_ms").asLong() : defaultTimeout);
        return a.toString();
    }

    private static String cmdline(JsonNode b) {
        if (b.path("argv").isArray()) {
            List<String> ss = new ArrayList<>();
            b.get("argv").forEach(x -> ss.add(x.asText()));
            return String.join(" ", ss);
        }
        return b.path("command").asText();
    }

    /** The checks exec and a command's start share: the id, the strict body, exactly one of argv and command. */
    private JsonNode commandBody(Ctx c, String id) {
        if (badId(c, id)) {
            return null;
        }
        JsonNode b = c.body == null ? M.createObjectNode() : c.body;
        List<String> u = unknownKeys(b, "argv", "command", "env", "cwd", "stdin", "timeout_ms");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return null;
        }
        if (b.has("argv") == b.has("command")) {
            c.validationError("Send either argv (a program and its arguments) or command (run by /bin/sh -c), not both");
            return null;
        }
        return b;
    }

    /**
     * The run of a keyed (or unkeyed) command: the same key and the same command attach to the first run; another
     * command under the key is idempotency_key_reused; another project's run is never answered from.
     */
    private ExecRun attach(Ctx c, Map<String, ExecRun> table, String kind, String id, String digest,
            List<List<ExecStep>> plans, List<ExecStep> fallback) {
        boolean keyed = !c.idemKey.isEmpty();
        String wf = keyed ? "sandbox-" + kind + "-key-" + sha(c.who.project() + "\n" + c.idemKey)
                : "sandbox-" + kind + "-" + id + "-" + UUID.randomUUID();
        ExecRun run = table.get(wf);
        if (run != null) {
            if (!run.project.equals(c.who.project()) || !run.digest.equals(digest)) {
                c.answer(keyed ? KEY_REUSED : OUTCOME_UNKNOWN);
                return null;
            }
            return run;
        }
        run = new ExecRun();
        run.project = c.who.project();
        run.digest = digest;
        run.steps = plans.isEmpty() ? fallback : plans.remove(0);
        table.put(wf, run);
        return run;
    }

    private static String wfOf(Map<String, ExecRun> table, ExecRun run) {
        for (Map.Entry<String, ExecRun> e : table.entrySet()) {
            if (e.getValue() == run) {
                return e.getKey();
            }
        }
        return "";
    }

    private void postExec(Ctx c, String id) {
        JsonNode b = commandBody(c, id);
        if (b == null) {
            return;
        }
        Row row = liveRow(id, c.who.project());
        if (row == null) {
            c.answer(NOT_FOUND);
            return;
        }
        // a paused sandbox refuses a command; a suspended one is resumed by it (resumed: true)
        if (row.sb.status.equals("paused")) {
            c.answer(NOT_RUNNING);
            return;
        }
        boolean resumed = row.sb.status.equals("suspended");
        if (resumed) {
            row.sb.status = "running";
        }
        String digest = digest(id, b, 30000);
        int before = runs.size();
        ExecRun run = attach(c, runs, "exec", id, digest, execPlans, List.of(ExecStep.ok()));
        if (run == null) {
            return;
        }
        if (runs.size() > before) {
            runsStarted++; // the command runs once per id
        }
        ExecStep step = run.steps.get(Math.min(run.served, run.steps.size() - 1));
        run.served++;
        if (step.pending()) {
            c.send(202, execPendingBody(wfOf(runs, run)));
        } else if (step.answer() != null) {
            Ans a = step.answer();
            if (!c.idemKey.isEmpty() && RAN_NOTHING.contains(a.code())) {
                a = a.withHint(KEYED_RAN_NOTHING_HINT);
            }
            c.answer(a);
        } else {
            // duration_ms carries a fraction, as production's does (the 20 Nov live test broke a client on it)
            Map<String, Object> res = obj("exit_code", 0, "signal", null, "stdout", "ran: " + cmdline(b) + "\n",
                    "stderr", "", "stdout_truncated", false, "stderr_truncated", false, "duration_ms", 12.5);
            if (resumed) {
                res.put("resumed", true);
            }
            res.putAll(step.result());
            c.send(200, res);
        }
    }

    private void deleteOne(Ctx c, String id) {
        if (badId(c, id) || !emptyBodyOrRefuse(c)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        String wf = "sandbox-delete-" + id + "-" + UUID.randomUUID();
        Runnable gone = () -> {
            r.deleted = true;
            r.deleting = false;
        };
        if (pendingDelete > 0) {
            r.deleting = true;
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingDelete;
            w.onDone = gone;
            pendingDelete = 0;
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 204 once the sandbox is gone."));
            return;
        }
        gone.run();
        c.send(204, null);
    }

    private void getRequest(Ctx c, String wf) {
        if (!REQUEST_ID_RE.matcher(wf).matches()) {
            c.validationError("A request id is the workflow_id that a request answered with 202", "workflow_id");
            return;
        }
        Workflow w = workflows.get(wf);
        if (w == null || !w.project.equals(c.who.project())) {
            c.answer(REQUEST_NOT_FOUND);
            return;
        }
        if (w.reads > 0) { // still RUNNING
            w.reads--;
            c.send(202, pendingBody(wf, "Ask again in a moment: GET " + requestPath(wf) + "."));
            return;
        }
        freeCreating.remove(w.project, wf); // a free create's claim is given back once its request has ended
        if (w.onDone != null && w.failure == null) {
            w.onDone.run();
            w.onDone = null;
        }
        if (w.failure != null) {
            c.answer(w.failure);
            return;
        }
        String id = wf.toLowerCase();
        if (w.typ.equals("close")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> v = (Map<String, Object>) w.value;
            c.send(200, closeAnswer(v));
        } else if (w.typ.equals("extend") || w.typ.equals("state") || w.typ.equals("resize") || w.typ.equals("egress")
                || w.typ.equals("lifecycle") || w.typ.equals("secrets") || w.typ.equals("ssh")) {
            // a lifecycle change, a change of secrets and a change of SSH keys answer 200 as the change does
            c.send(200, w.value);
        } else if (w.typ.equals("open") || w.typ.equals("snapshot") || id.startsWith("sandbox-create-")
                || id.startsWith("sandbox-dns-add-") || id.startsWith("sandbox-fork-")
                || id.startsWith("sandbox-template-build-")) {
            // a fork answers 201 with the copy, as a create does; a snapshot's take 201 with the snapshot (its id's
            // whole shape tells it from a snapshot's delete, which answers 204)
            c.send(201, w.value);
        } else {
            c.send(204, null);
        }
    }

    private FName addName(Row r, int port, String domain) {
        FName n = new FName();
        n.id = String.valueOf(nextNameId++);
        n.domain = domain;
        n.port = port;
        n.url = "https://" + domain;
        r.sb.dns.add(n);
        if (r.sb.publicAddress == null) {
            r.sb.publicAddress = "203.0.113.20";
        }
        return n;
    }

    private void postDns(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        JsonNode b = c.body == null ? M.createObjectNode() : c.body;
        List<String> u = unknownKeys(b, "port", "domain");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        JsonNode pn = b.get("port");
        if (pn == null || !pn.isIntegralNumber() || pn.asInt() < 1 || pn.asInt() > 65535) {
            c.validationError("Number must be less than or equal to 65535", "port");
            return;
        }
        int port = pn.asInt();
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (!r.sb.isPublic) {
            c.answer(NOT_PUBLIC);
            return;
        }
        if (r.deleting) {
            c.answer(ENDING);
            return;
        }
        String wf = "sandbox-dns-add-" + id + "-" + port;
        for (FName n : r.sb.dns) {
            if (n.port == port) {
                c.answer(PORT_NAMED);
                return;
            }
        }
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(PORT_NAMED);
            return;
        }
        String domain = b.path("domain").asText("");
        if (domain.isEmpty()) {
            domain = (r.sb.name != null ? r.sb.name : "sandbox") + "-" + port + "-x1.redu.cloud";
        }
        String d = domain;
        if (pendingDnsAdd > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingDnsAdd;
            pendingDnsAdd = 0;
            w.onDone = () -> w.value = addName(r, port, d).view();
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 201 with the name once it serves."));
            return;
        }
        c.send(201, addName(r, port, d).view());
    }

    private void deleteDns(Ctx c, String id, String dnsId) {
        if (badId(c, id)) {
            return;
        }
        if (!dnsId.matches("^\\d{1,10}$")) {
            c.validationError("A name's id is the `id` GET /v1/sandboxes/:id lists in `dns`", "dns_id");
            return;
        }
        Row r = rows.get(id);
        if (r == null || !r.project.equals(c.who.project())) { // a deleted sandbox's names too
            c.answer(NOT_FOUND);
            return;
        }
        String nid = String.valueOf(Long.parseLong(dnsId));
        if (r.sb.dns.stream().noneMatch(x -> x.id.equals(nid))) {
            c.answer(NAME_NOT_FOUND);
            return;
        }
        Runnable remove = () -> r.sb.dns.removeIf(x -> x.id.equals(nid));
        String wf = "sandbox-dns-remove-" + id + "-" + nid + "-" + UUID.randomUUID();
        if (pendingDnsRemove > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingDnsRemove;
            w.onDone = remove;
            pendingDnsRemove = 0;
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 204 once the name is gone."));
            return;
        }
        remove.run();
        c.send(204, null);
    }

    private boolean terminalBusy(Ctx c, String wf) {
        Workflow w = workflows.get(wf);
        if (w != null && w.reads > 0) {
            c.answer(new Ans(409, "terminal_busy", "The terminal of this sandbox is being opened or closed already.",
                    "Wait for that request to finish (GET " + requestPath(wf) + "), then try again."));
            return true;
        }
        return false;
    }

    private void postTerminal(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        // cols and rows 1 to 1000, idle_timeout_s 60 to 3600 (strict; no body is fine)
        if (badStreamBody(c, "cols", "rows", "idle_timeout_s")) {
            return;
        }
        c.ex.getResponseHeaders().set("Cache-Control", "no-store");
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        // through the platform's websocket first, any live sandbox, private ones included
        if (streams) {
            if (r.deleting) {
                c.answer(NOT_RUNNING);
                return;
            }
            openStream(c, id, "terminal");
            return;
        }
        if (!r.sb.isPublic) {
            c.answer(NOT_PUBLIC);
            return;
        }
        if (r.deleting) {
            c.answer(ENDING);
            return;
        }
        String wf = "sandbox-terminal-" + id;
        if (terminalBusy(c, wf)) {
            return;
        }
        byte[] pw = new byte[24];
        new java.security.SecureRandom().nextBytes(pw);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(pw);
        passwords.add(password);
        java.util.function.Supplier<Map<String, Object>> open = () -> {
            FName name = null;
            for (FName n : r.sb.dns) {
                if (n.port == 7681) {
                    name = n;
                }
            }
            if (name == null) {
                name = addName(r, 7681, (r.sb.name != null ? r.sb.name + "-terminal" : "terminal") + "-x2.redu.cloud");
            }
            r.terminal = true;
            return obj("dns_id", name.id, "domain", name.domain, "port", 7681, "url", name.url, "username", "redu");
        };
        if (pendingTermOpen > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingTermOpen;
            w.typ = "open";
            w.failure = nextTerminalFailure;
            nextTerminalFailure = null;
            pendingTermOpen = 0;
            if (w.failure == null) {
                w.onDone = () -> w.value = open.get();
            }
            workflows.put(wf, w);
            Map<String, Object> body = pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 201 with the terminal's url once it serves. The username and password are here, and only here.");
            body.put("kind", "web");
            body.put("username", "redu");
            body.put("password", password);
            body.put("note", TERMINAL_NOTE);
            c.send(202, body);
            return;
        }
        Map<String, Object> v = obj("kind", "web");
        v.putAll(open.get());
        v.put("password", password);
        v.put("note", TERMINAL_NOTE);
        c.send(201, v);
    }

    static Map<String, Object> closeAnswer(Map<String, Object> v) {
        String term = (String) v.get("terminal");
        if (!"stopped".equals(term) && !"none".equals(term)) {
            term = "not_stopped";
        }
        Map<String, Object> out = obj("id", v.get("id"), "terminal", term, "stopped", term.equals("stopped"), "dns_id",
                v.get("dns_id"), "note", CLOSE_NOTE.get(term));
        // what the close says of the terminals through the platform
        if (v.get("engine") instanceof Map<?, ?> engine && engine.get("ended") instanceof Integer n) {
            out.put("platform_terminals", "ended");
            out.put("platform_terminals_ended", n);
            out.put("platform_terminals_note", n == 0
                    ? "No terminal through the platform was open: none was ended. A token handed out before this no "
                            + "longer opens one."
                    : n + " terminal(s) through the platform ended now; a token handed out before this no longer opens one.");
        } else {
            out.put("platform_terminals", "not_closed");
            out.put("platform_terminals_note", TERMINALS_NOT_CLOSED);
        }
        if (term.equals("not_stopped")) {
            out.put("hint", CLOSE_HINT);
        }
        return out;
    }

    private void deleteTerminal(Ctx c, String id) {
        if (badId(c, id) || !emptyBodyOrRefuse(c)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        String wf = "sandbox-terminal-" + id;
        if (terminalBusy(c, wf)) {
            return;
        }
        java.util.function.Supplier<Map<String, Object>> closeIt = () -> {
            String term = !r.sb.status.equals("running") ? "not_stopped" : r.terminal ? "stopped" : "none";
            r.terminal = false;
            Object dnsId = null;
            for (FName n : r.sb.dns) {
                if (n.port == 7681) {
                    dnsId = n.id;
                }
            }
            r.sb.dns.removeIf(n -> n.port == 7681);
            Map<String, Object> v = obj("id", id, "terminal", term, "dns_id", dnsId);
            if (streams) { // a terminal's close answer.engine: the sessions through the platform it ended
                int endedNow = (int) openSessions.stream().filter(x -> x.sandbox().equals(id) && x.kind().equals("terminal"))
                        .count();
                openSessions.removeIf(x -> x.sandbox().equals(id) && x.kind().equals("terminal"));
                v.put("engine", obj("ended", endedNow));
            }
            return v;
        };
        if (pendingTermClose > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingTermClose;
            w.typ = "close";
            pendingTermClose = 0;
            w.onDone = () -> w.value = closeIt.get();
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 200 once the terminal is closed."));
            return;
        }
        c.send(200, closeAnswer(closeIt.get()));
    }

    // ------------------------------------------------------------------------------------------------------------
    // a sandbox's lifetime (the API of 1 Dec 2026: a create's or an extend's timeout_s)

    /** The largest finite timeout_s the platform takes: its longest life, or with no cap the ceiling (365 days). */
    long platformMaxTimeoutS() {
        return maxLifetimeDays == 0 ? LIFETIME_CEILING_S : maxLifetimeDays * 86400L;
    }

    static String secondsText(long s) {
        return s + " (" + Math.round(s / 86400.0) + " days)";
    }

    /**
     * A create's or an extend's timeout_s (0 is no end where the platform offers it) and a fork's or a lifecycle
     * change's timeout_s: the issue on timeout_s, or null. An API from before 1 Dec 2026 takes 60 seconds and up only.
     */
    String lifetimeIssue(JsonNode t, boolean noEndField) {
        if (t == null || !t.isIntegralNumber()) {
            return "Expected number";
        }
        long v = t.asLong();
        boolean offered = lifetimes && maxLifetimeDays == 0;
        if (noEndField && lifetimes && v == 0) {
            return offered ? null : "timeout_s 0 asks for a sandbox with no end, which is not offered yet: give "
                    + "timeout_s in seconds, 60 to " + secondsText(platformMaxTimeoutS()) + ".";
        }
        if (v < 60) {
            return "timeout_s is at least 60" + (noEndField && offered ? ", or 0 for a sandbox with no end" : "") + ".";
        }
        if (v > platformMaxTimeoutS()) {
            return "timeout_s is at most " + secondsText(platformMaxTimeoutS());
        }
        return null;
    }

    /**
     * The longest a sandbox lives after its start (null: no longest life), the
     * largest finite timeout_s, and whether no end may be asked for ("yes", "needs_card", "not_for_free" or
     * "not_offered").
     */
    record Policy(Long maxLifetimeS, long maxTimeoutS, String noEnd) {
    }

    /**
     * For the account's free sandbox 30 days and
     * never no end, whatever the account and the platform's setting; for a project's account with a card the platform's
     * (30 to 365 days, or no cap with no end on offer); with no card 30 days and never no end.
     */
    Policy policyOf(String project, boolean free) {
        boolean offered = maxLifetimeDays == 0;
        Long platform = offered ? null : maxLifetimeDays * 86400L;
        if (free || noCard.contains(project)) {
            long max = platform == null ? NO_CARD_LIFETIME_S : Math.min(platform, NO_CARD_LIFETIME_S);
            return new Policy(max, max, free ? "not_for_free" : offered ? "needs_card" : "not_offered");
        }
        return new Policy(platform, platform == null ? LIFETIME_CEILING_S : platform, offered ? "yes" : "not_offered");
    }

    /** Answers why this caller may not have this lifetime, or answers nothing (false). */
    private boolean lifetimeRefused(Ctx c, Policy p, long secs, boolean volumes) {
        if (!lifetimes) {
            return false;
        }
        if (secs == 0) {
            if (p.noEnd().equals("not_for_free")) {
                c.answer(FREE_NO_END);
                return true;
            }
            if (p.noEnd().equals("needs_card")) {
                c.answer(NO_END_NEEDS_CARD);
                return true;
            }
            if (!p.noEnd().equals("yes")) {
                c.validationError("timeout_s 0 asks for a sandbox with no end, which is not offered yet: give timeout_s in "
                        + "seconds, 60 to " + secondsText(platformMaxTimeoutS()) + ".", "timeout_s");
                return true;
            }
            if (volumes) {
                c.validationError(NO_END_WITH_VOLUMES_TEXT, "timeout_s");
                return true;
            }
            return false;
        }
        if (secs > p.maxTimeoutS()) {
            c.validationError(p.noEnd().equals("not_for_free")
                    ? "timeout_s is at most " + secondsText(p.maxTimeoutS()) + " for the free sandbox: give a shorter "
                            + "timeout_s, or create a paid sandbox for a longer life."
                    : "timeout_s is at most " + secondsText(p.maxTimeoutS()) + " for an account with no card: add a "
                            + "payment method for longer lives, or give a shorter timeout_s.", "timeout_s");
            return true;
        }
        return false;
    }

    /** The project's live free sandbox, or null. */
    private String liveFreeSandbox(String project) {
        for (Row r : rows.values()) {
            if (r.project.equals(project) && !r.deleted && r.sb.free) {
                return r.sb.id;
            }
        }
        return null;
    }

    /** Whether the account can have its free sandbox now, and its hours this month. */
    private Map<String, Object> freeSandboxView(String project) {
        Ans refusal = freeRefusals.get(project);
        double used = hoursOf(freeSeconds.getOrDefault(project, 0.0));
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        Map<String, Object> reason = null;
        if (refusal != null) {
            reason = obj("code", refusal.code(), "message", refusal.message());
            if (refusal.hint() != null) {
                reason.put("hint", refusal.hint());
            }
        }
        return obj("available", refusal == null, "reason", reason, "size", obj("vcpus", 1, "memory_mb", 1024),
                "hours_per_month", FREE_HOURS, "hours_used", used,
                "hours_left", Math.max(0, Math.round((FREE_HOURS - used) * 100) / 100.0),
                "month", String.format("%04d-%02d", today.getYear(), today.getMonthValue()),
                "resets_at", nextMonthStart().toString(), "sandbox_id", liveFreeSandbox(project),
                "counted", FREE_COUNTED_TEXT, "at_limit", FREE_AT_LIMIT_TEXT,
                "max_lifetime_s", policyOf(project, true).maxTimeoutS());
    }

    // ------------------------------------------------------------------------------------------------------------
    // extend (and no end)

    private void postExtend(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        JsonNode b = c.body;
        if (b == null || !b.isObject()) {
            c.validationError("Required", "timeout_s");
            return;
        }
        List<String> u = unknownKeys(b, "timeout_s");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        JsonNode t = b.get("timeout_s");
        if (t == null) {
            c.validationError("Required", "timeout_s");
            return;
        }
        String issue = lifetimeIssue(t, true);
        if (issue != null) {
            c.validationError(issue, "timeout_s");
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(DELETING);
            return;
        }
        long secs = t.asLong();
        // its lifetime for this caller: the account's free sandbox its own (30 days, never no end: 403
        // free_sandbox_options), any other this caller's account's
        Policy pol = policyOf(c.who.project(), r.sb.free);
        if (lifetimeRefused(c, pol, secs, r.sb.volumes != null && !r.sb.volumes.isEmpty())) {
            return;
        }
        Ans failure = null;
        if (secs == 0 && r.sb.expiresAt != null && noEndUnavailable) { // the service kept its end: nothing changed
            noEndUnavailable = false;
            failure = NO_END_UNAVAILABLE;
        }
        String wf = "sandbox-extend-" + id + "-" + UUID.randomUUID();
        java.util.function.Supplier<Map<String, Object>> apply = () -> {
            Instant old = r.sb.expiresAt;
            if (old == null) { // a live sandbox with no end is never sent an extend: answered as read, still with none
                Map<String, Object> v = r.sb.view();
                v.put("previous_expires_at", null);
                v.put("capped", false);
                v.put("extended", false);
                return v;
            }
            if (secs == 0) { // its end taken away: no end now, and extended since it had an end before
                r.sb.expiresAt = null;
                Map<String, Object> v = r.sb.view();
                v.put("previous_expires_at", old.toString());
                v.put("capped", false);
                v.put("extended", true);
                return v;
            }
            // the sandbox service's extend: the later of the current end and min(now + timeout_s, began + the caller's
            // longest life), with no cut where there is none
            Instant most = pol.maxLifetimeS() == null ? null : r.sb.createdAt.plusSeconds(pol.maxLifetimeS());
            Instant asked = Instant.now().plusSeconds(secs);
            Instant end = most != null && asked.isAfter(most) ? most : asked;
            if (old.isAfter(end)) {
                end = old;
            }
            r.sb.expiresAt = end;
            Map<String, Object> v = r.sb.view();
            v.put("previous_expires_at", old.toString());
            v.put("capped", most != null && asked.isAfter(most));
            v.put("extended", end.isAfter(old));
            return v;
        };
        if (pendingExtend > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingExtend;
            w.typ = "extend";
            w.failure = failure;
            pendingExtend = 0;
            if (failure == null) {
                w.onDone = () -> w.value = apply.get();
            }
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 200 with the sandbox once extended."));
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, apply.get());
    }

    // ------------------------------------------------------------------------------------------------------------
    // pause, resume, suspend

    private void postState(Ctx c, String id, String action) {
        if (badId(c, id) || !emptyBodyOrRefuse(c)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(NOT_RUNNING);
            return;
        }
        String wf = "sandbox-state-" + id; // one id per sandbox
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(new Ans(409, "sandbox_state_busy", "A pause, suspend or resume of this sandbox is already under way.",
                    "Wait for it (GET " + requestPath(wf) + "), then try again."));
            return;
        }
        String before = r.sb.status;
        Ans failure = null;
        if (action.equals("pause") && before.equals("suspended")) {
            failure = SUSPENDED;
        } else if (action.equals("suspend") && cannotSuspend) {
            failure = CANNOT_SUSPEND;
            cannotSuspend = false;
        } else if (action.equals("resume") && before.equals("suspended") && resumeUnavailable) {
            failure = RESUME_UNAVAILABLE;
            resumeUnavailable = false;
        }
        String target = Map.of("pause", "paused", "suspend", "suspended", "resume", "running").get(action);
        java.util.function.Supplier<Map<String, Object>> apply = () -> {
            r.sb.status = target;
            Map<String, Object> v = obj("id", id, "action", action, "status", target, "expires_at",
                    r.sb.expiresAtText());
            if (before.equals(target)) {
                v.put("already", true);
            }
            if (action.equals("resume") && before.equals("suspended")) {
                v.put("from", "disk");
            }
            return v;
        };
        if (pendingState > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingState;
            w.typ = "state";
            w.failure = failure;
            pendingState = 0;
            if (failure == null) {
                w.onDone = () -> w.value = apply.get();
            }
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 200 with the sandbox's state once done."));
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, apply.get());
    }

    // ------------------------------------------------------------------------------------------------------------
    // files

    private Row fileTarget(Ctx c, String id) {
        if (badId(c, id)) {
            return null;
        }
        String path = c.query.get("path");
        if (path == null || path.length() > 4096 || !path.startsWith("/") || path.indexOf('\0') >= 0) {
            c.validationError("path is an absolute path of at most 4096 characters", "path");
            return null;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return null;
        }
        if (r.sb.status.equals("paused")) {
            c.answer(NOT_RUNNING);
            return null;
        }
        if (r.sb.status.equals("suspended")) { // a file call wakes it, as a command does
            r.sb.status = "running";
        }
        return r;
    }

    static final Pattern RANGE_RE = Pattern.compile("^bytes=(\\d+)-(\\d*)$");

    private void getFile(Ctx c, String id) {
        if (fileTarget(c, id) == null) {
            return;
        }
        String path = c.query.get("path");
        Map<String, byte[]> fs = files.get(id);
        byte[] file = fs == null ? null : fs.get(path);
        if (file == null) {
            c.answer(FILE_NOT_FOUND);
            return;
        }
        int size = file.length;
        c.ex.getResponseHeaders().set("Accept-Ranges", "bytes");
        String rng = c.ex.getRequestHeaders().getFirst("Range");
        if (rng == null || rng.isEmpty()) {
            if (size > fileReadMax) {
                c.send(413, obj("error", obj("code", "file_too_large", "message",
                        "The file is " + size + " bytes, more than one read answers (" + fileReadMax + ").", "hint",
                        "Read it in ranges: send a Range header (bytes=0-8388607, then on).")));
                return;
            }
            c.send(200, file.clone());
            return;
        }
        Matcher m = RANGE_RE.matcher(rng);
        if (!m.matches()) {
            c.validationError("Range is one range: bytes=start-end or bytes=start-", "range");
            return;
        }
        long first = Long.parseLong(m.group(1));
        long askedLast = m.group(2).isEmpty() ? size - 1 : Long.parseLong(m.group(2));
        if (first >= size || askedLast < first) {
            c.ex.getResponseHeaders().set("Content-Range", "bytes */" + size);
            c.send(416, obj("error", obj("code", "range_not_satisfiable", "message",
                    "The range starts at or after the end of the file (" + size + " bytes).")));
            return;
        }
        long last = Math.min(askedLast, size - 1);
        last = Math.min(last, first + fileReadMax - 1);
        c.ex.getResponseHeaders().set("Content-Range",
                "bytes " + first + "-" + last + "/" + (unknownSize ? "*" : String.valueOf(size)));
        c.send(206, Arrays.copyOfRange(file, (int) first, (int) last + 1));
    }

    private void putFileRoute(Ctx c, String id) {
        if (fileTarget(c, id) == null) {
            return;
        }
        String path = c.query.get("path");
        String mode = c.query.get("mode");
        if (mode != null && !mode.matches("^[0-7]{3,4}$")) {
            c.validationError("mode is 3 or 4 octal digits", "mode");
            return;
        }
        if (c.raw.length > 12517376) {
            c.send(413, obj("error", obj("code", "file_too_large", "message", "A file is at most 12517376 bytes.")));
            return;
        }
        files.computeIfAbsent(id, k -> new HashMap<>()).put(path, c.raw.clone());
        fileModes.put(id + path, mode);
        c.send(200, obj("path", path, "bytes", c.raw.length));
    }

    // ------------------------------------------------------------------------------------------------------------
    // background commands

    private void postCommand(Ctx c, String id) {
        JsonNode b = commandBody(c, id);
        if (b == null) {
            return;
        }
        if (b.has("timeout_ms")) {
            JsonNode t = b.get("timeout_ms");
            if (!t.isIntegralNumber() || t.asLong() < 1000 || t.asLong() > 3600000) {
                c.validationError("Number must be less than or equal to 3600000", "timeout_ms");
                return;
            }
        }
        Row row = liveRow(id, c.who.project());
        if (row == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (row.sb.status.equals("paused")) {
            c.answer(NOT_RUNNING);
            return;
        }
        ExecRun run = attach(c, startRuns, "command", id, digest(id, b, 3600000), startPlans, List.of(ExecStep.ok()));
        if (run == null) {
            return;
        }
        ExecStep step = run.steps.get(Math.min(run.served, run.steps.size() - 1));
        run.served++;
        if (step.pending()) {
            c.send(202, execPendingBody(wfOf(startRuns, run)));
            return;
        }
        if (step.answer() != null) {
            Ans a = step.answer();
            if (!c.idemKey.isEmpty() && RAN_NOTHING.contains(a.code())) {
                a = a.withHint(KEYED_RAN_NOTHING_HINT);
            }
            c.answer(a);
            return;
        }
        if (run.command == null) {
            // the command starts once per id; 16 running per sandbox at most
            long running = commands.values().stream().filter(x -> x.sandbox.equals(id) && x.status.equals("running"))
                    .count();
            if (running >= 16) {
                c.answer(COMMANDS_BUSY);
                return;
            }
            if (row.sb.status.equals("suspended")) {
                row.sb.status = "running";
            }
            commandsStarted++;
            FCommand x = new FCommand();
            x.sandbox = id;
            x.cmdline = cmdline(b);
            x.script = new ArrayList<>(commandScripts.isEmpty()
                    ? List.of(new CommandStep("ran: " + x.cmdline + "\n", null, 0, null))
                    : commandScripts.remove(0));
            commands.put(x.id, x);
            run.command = x;
        }
        c.send(202, obj("command", run.command.view()));
    }

    private boolean commandRow(Ctx c, String id) {
        if (badId(c, id)) {
            return false;
        }
        if (liveRow(id, c.who.project()) == null) {
            c.answer(NOT_FOUND);
            return false;
        }
        return true;
    }

    private void listCommands(Ctx c, String id) {
        if (!commandRow(c, id)) {
            return;
        }
        List<Object> out = new ArrayList<>();
        for (FCommand x : commands.values()) {
            if (x.sandbox.equals(id)) {
                out.add(x.view());
            }
        }
        c.send(200, obj("commands", out));
    }

    /** One step of the command's script: its output so far, and perhaps its end. */
    private void advance(FCommand x) {
        if (!x.status.equals("running")) {
            return;
        }
        if (x.pid == null) {
            x.pid = 4242;
        }
        if (x.script.isEmpty()) {
            return;
        }
        CommandStep step = x.script.remove(0);
        for (String k : List.of("stdout", "stderr")) {
            String add = k.equals("stdout") ? step.stdout() : step.stderr();
            byte[] cur = x.out.get(k);
            byte[] addB = add == null ? new byte[0] : add.getBytes(StandardCharsets.UTF_8);
            byte[] buf = Arrays.copyOf(cur, cur.length + addB.length);
            System.arraycopy(addB, 0, buf, cur.length, addB.length);
            if (buf.length > keepBytes) { // only the last keepBytes are kept: what goes before is lost
                int drop = buf.length - keepBytes;
                x.dropped.put(k, x.dropped.get(k) + drop);
                buf = Arrays.copyOfRange(buf, drop, buf.length);
            }
            x.out.put(k, buf);
        }
        if (step.lost() != null) {
            x.status = "lost";
            x.errText = step.lost();
        }
        if (step.exit() != null) {
            x.status = "exited";
            x.exitCode = step.exit();
        }
        if (!x.status.equals("running")) {
            x.endedAt = Instant.now().toString();
            x.durationMs = 1234.5;
        }
    }

    private void getCommand(Ctx c, String id, String cid) {
        if (!commandRow(c, id)) {
            return;
        }
        FCommand x = commands.get(cid);
        if (x == null || !x.sandbox.equals(id)) {
            c.answer(COMMAND_NOT_FOUND);
            return;
        }
        Map<String, Long> nums = new HashMap<>();
        for (Map.Entry<String, Long> e : Map.of("stdout_offset", 1L << 53, "stderr_offset", 1L << 53, "wait_ms",
                20000L).entrySet()) {
            String v = c.query.getOrDefault(e.getKey(), "0");
            long n;
            try {
                n = Long.parseLong(v);
            } catch (NumberFormatException ex) {
                n = -1;
            }
            if (n < 0 || n > e.getValue()) {
                c.validationError("An offset is a whole number, wait_ms 0 to 20000", "query");
                return;
            }
            nums.put(e.getKey(), n);
        }
        advance(x);
        Map<String, Object> out = obj("command", x.view());
        for (String k : List.of("stdout", "stderr")) {
            long asked = nums.get(k + "_offset");
            long base = x.dropped.get(k);
            byte[] buf = x.out.get(k);
            long end = base + buf.length;
            long from = Math.min(Math.max(asked, base), end);
            long upto = Math.min(from + maxOutputBytes, end);
            long lost = asked < base ? base - asked : 0;
            out.put(k, new String(Arrays.copyOfRange(buf, (int) (from - base), (int) (upto - base)),
                    StandardCharsets.UTF_8));
            out.put(k + "_offset", from);
            out.put(k + "_next", upto);
            out.put(k + "_lost", lost);
            out.put(k + "_more", upto < end);
        }
        c.send(200, out);
    }

    private void deleteCommand(Ctx c, String id, String cid) {
        if (!commandRow(c, id)) {
            return;
        }
        String sig = c.query.getOrDefault("signal", "").toUpperCase();
        if (sig.isEmpty()) {
            sig = "TERM";
        }
        if (sig.startsWith("SIG")) {
            sig = sig.substring(3);
        }
        Integer num = SIGNAL_NUMBERS.get(sig);
        if (num == null) {
            c.validationError("signal is one of TERM, KILL, INT, HUP, QUIT, USR1, USR2", "signal");
            return;
        }
        FCommand x = commands.get(cid);
        if (x == null || !x.sandbox.equals(id)) {
            c.answer(COMMAND_NOT_FOUND);
            return;
        }
        if (x.status.equals("running")) {
            x.status = "exited";
            x.sig = num;
            x.endedAt = Instant.now().toString();
            x.durationMs = 25.4;
            x.script.clear();
        }
        c.send(202, obj("command", x.view()));
    }

    // ------------------------------------------------------------------------------------------------------------
    // snapshots

    private boolean badSnapshotId(Ctx c, String sid) {
        if (!UUID_RE.matcher(sid).matches()) {
            c.validationError("A snapshot id is a UUID (see GET /v1/sandboxes/snapshots)", "snapshot_id");
            return true;
        }
        return false;
    }

    private FSnapshot liveSnapshot(String sid, String project) {
        FSnapshot s = snapshots.get(sid);
        return s != null && s.project.equals(project) ? s : null;
    }

    private void postSnapshot(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        // no body, or {name?}, strict
        JsonNode b = c.body == null ? M.createObjectNode() : c.body;
        List<String> u = b.isObject() ? unknownKeys(b, "name") : List.of("body");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        if (b.has("name") && (!b.get("name").isTextual() || b.get("name").asText().isBlank()
                || b.get("name").asText().length() > 255)) {
            c.validationError("String must contain at least 1 character(s)", "name");
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(SNAPSHOT_NOT_POSSIBLE);
            return;
        }
        String wf = "sandbox-snapshot-" + id; // one take at a time per sandbox
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(new Ans(409, "snapshot_in_progress", "A snapshot of this sandbox is already being taken.",
                    "Wait for it (GET " + requestPath(wf) + "), then try again."));
            return;
        }
        Ans failure = nextSnapshotFailure;
        nextSnapshotFailure = null;
        if (failure == null && r.sb.status.equals("suspended")) {
            failure = SNAPSHOT_NOT_POSSIBLE;
        }
        if (failure == null && snapshots.values().stream().filter(s -> s.project.equals(c.who.project())).count()
                >= snapshotLimit) {
            failure = SNAPSHOT_LIMIT;
        }
        String project = c.who.project();
        String name = b.has("name") ? b.get("name").asText().trim() : null;
        java.util.function.Supplier<Map<String, Object>> take = () -> {
            FSnapshot s = new FSnapshot();
            s.project = project;
            s.name = name;
            s.sandboxId = id;
            s.template = r.sb.template;
            s.vcpus = r.sb.vcpus;
            s.memoryMb = r.sb.memoryMb;
            s.diskGb = r.sb.diskGb;
            snapshots.put(s.id, s);
            return s.view();
        };
        if (pendingSnapshot > 0) {
            Workflow w = new Workflow();
            w.project = project;
            w.reads = pendingSnapshot;
            w.typ = "snapshot";
            w.failure = failure;
            pendingSnapshot = 0;
            if (failure == null) {
                w.onDone = () -> w.value = take.get();
            }
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 201 with the snapshot once it is taken, or why it was not."));
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(201, take.get());
    }

    private void listSnapshotsRoute(Ctx c) {
        if (pendingSnapshotList > 0) {
            pendingSnapshotList--;
            c.send(202, pendingBody("sandbox-snapshots-" + c.who.project() + "-" + UUID.randomUUID(),
                    "Ask again in a moment."));
            return;
        }
        List<Object> out = new ArrayList<>();
        for (FSnapshot s : snapshots.values()) {
            if (s.project.equals(c.who.project())) {
                out.add(s.view());
            }
        }
        c.send(200, obj("snapshots", out));
    }

    private void getSnapshotRoute(Ctx c, String sid) {
        if (badSnapshotId(c, sid)) {
            return;
        }
        FSnapshot s = liveSnapshot(sid, c.who.project());
        if (s == null) {
            c.answer(SNAPSHOT_NOT_FOUND);
            return;
        }
        c.send(200, s.view());
    }

    private void deleteSnapshotRoute(Ctx c, String sid) {
        if (badSnapshotId(c, sid) || !emptyBodyOrRefuse(c)) {
            return;
        }
        FSnapshot s = liveSnapshot(sid, c.who.project());
        if (s == null) {
            c.answer(SNAPSHOT_NOT_FOUND);
            return;
        }
        if (!s.status.equals("available") && !s.status.equals("error")) {
            c.answer(SNAPSHOT_DELETING);
            return;
        }
        String wf = "sandbox-snapshot-delete-" + sid + "-" + UUID.randomUUID();
        Runnable gone = () -> snapshots.remove(sid);
        if (pendingSnapshotDelete > 0) {
            s.status = "deleting";
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingSnapshotDelete;
            w.onDone = gone;
            pendingSnapshotDelete = 0;
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf) + " answers 204 once the snapshot is gone."));
            return;
        }
        gone.run();
        c.send(204, null);
    }

    // ------------------------------------------------------------------------------------------------------------
    // fork

    private void postFork(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        JsonNode b = c.body == null ? M.createObjectNode() : c.body; // no body is a fork with every default
        List<String> u = b.isObject() ? unknownKeys(b, "name", "timeout_s", "env", "max_spend", "idle_pause_s")
                : List.of("body");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        if (b.has("timeout_s")) {
            String issue = lifetimeIssue(b.get("timeout_s"), false); // never 0, no end
            if (issue != null) {
                c.validationError(issue, "timeout_s");
                return;
            }
        }
        if (b.has("max_spend") && (!b.get("max_spend").isNumber() || b.get("max_spend").asDouble() < 0.1
                || b.get("max_spend").asDouble() > 1000)) {
            c.validationError("A spend cap is at least GBP 0.10", "max_spend");
            return;
        }
        if (b.has("idle_pause_s") && !idlePauseOk(b.get("idle_pause_s"))) {
            c.validationError(IDLE_PAUSE_TEXT, "idle_pause_s");
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(NOT_RUNNING);
            return;
        }
        // an account with no card is held to 30 days (the fork keeps its billing gates)
        if (b.has("timeout_s") && lifetimeRefused(c, policyOf(c.who.project(), false), b.get("timeout_s").asLong(), false)) {
            return;
        }
        Ans failure = nextForkFailure;
        nextForkFailure = null;
        String project = c.who.project();
        FSandbox orig = r.sb;
        java.util.function.Supplier<Map<String, Object>> copy = () -> addSandboxLocked(project, s -> {
            s.template = orig.template;
            s.isPublic = orig.isPublic;
            s.status = "running";
            s.forkedFrom = id;
            s.egress = orig.egress; // a fork copies the original's egress rules
            s.egressUpdatedAt = orig.egressUpdatedAt;
            s.vcpus = orig.vcpus;
            s.memoryMb = orig.memoryMb;
            s.diskGb = orig.diskGb;
            if (b.path("name").isTextual()) {
                s.name = b.get("name").asText();
            }
            if (b.has("timeout_s")) {
                s.expiresAt = s.createdAt.plusSeconds(b.get("timeout_s").asLong());
            }
            if (b.has("max_spend")) {
                s.maxSpend = b.get("max_spend").asDouble(); // its own cap: the original's is not copied
                s.spend = 0.0;
            }
            // its own idle pause, else the original's
            s.idlePauseS = b.has("idle_pause_s") ? Integer.valueOf(b.get("idle_pause_s").asInt()) : orig.idlePauseS;
        }).view();
        String wf = "sandbox-fork-" + UUID.randomUUID();
        if (pendingFork > 0) {
            Workflow w = new Workflow();
            w.project = project;
            w.reads = pendingFork;
            w.failure = failure;
            pendingFork = 0;
            if (failure == null) {
                w.onDone = () -> w.value = copy.get();
            }
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 201 with the new sandbox once it is running, or why the fork failed."));
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(201, copy.get());
    }

    // ------------------------------------------------------------------------------------------------------------
    // the connection log

    private void getEgressLog(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        for (String k : c.query.keySet()) {
            if (!k.equals("since") && !k.equals("limit")) {
                c.validationError("Unrecognized key(s) in object: '" + k + "'");
                return;
            }
        }
        String sinceText = c.query.getOrDefault("since", "0");
        if (!sinceText.matches("^\\d{1,16}$")) {
            c.validationError("since is a whole number: 0, or the next_since of the last answer", "since");
            return;
        }
        String limitText = c.query.getOrDefault("limit", "200");
        if (!limitText.matches("^\\d{1,3}$") || Integer.parseInt(limitText) < 1 || Integer.parseInt(limitText) > 500) {
            c.validationError("limit is a whole number from 1 to 500", "limit");
            return;
        }
        long since = Long.parseLong(sinceText);
        int limit = Integer.parseInt(limitText);
        if (liveRow(id, c.who.project()) == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (pendingEgressLog > 0) {
            pendingEgressLog--;
            c.send(202, pendingBody("sandbox-egress-log-" + id + "-" + since + "-" + limit, "Ask again in a moment."));
            return;
        }
        // Scans at most egressScan records after since; next_since is the last record scanned, connection or not.
        List<LogRecord> recs = egressLogs.getOrDefault(id, List.of());
        List<Object> events = new ArrayList<>();
        long cursor = since;
        boolean more = false;
        int scanned = 0;
        for (int i = 0; i < recs.size(); i++) {
            LogRecord rec = recs.get(i);
            if (rec.seq() <= cursor) {
                continue;
            }
            if (scanned >= egressScan) {
                more = true;
                break;
            }
            scanned++;
            cursor = rec.seq();
            if (rec.event() != null) {
                events.add(rec.event());
                if (events.size() >= limit) {
                    more = i < recs.size() - 1;
                    break;
                }
            }
        }
        c.send(200, obj("events", events, "next_since", cursor, "more", more));
    }

    // ------------------------------------------------------------------------------------------------------------
    // resize and the audit log

    /** The sandbox at its new size, its resize and its price (a resize's 200). */
    private Map<String, Object> resized(Row r, JsonNode b) {
        Map<String, Object> from = obj("vcpus", r.sb.vcpus, "memory_mb", r.sb.memoryMb);
        if (b.has("vcpus")) {
            r.sb.vcpus = b.get("vcpus").asInt();
        }
        if (b.has("memory_mb")) {
            r.sb.memoryMb = b.get("memory_mb").asInt();
        }
        Map<String, Object> to = obj("vcpus", r.sb.vcpus, "memory_mb", r.sb.memoryMb);
        double idle = Math.round(0.012 * r.sb.memoryMb / 1024 * 1e6) / 1e6;
        double busy = Math.round((0.038 * r.sb.vcpus + 0.012 * r.sb.memoryMb / 1024) * 1e6) / 1e6;
        Map<String, Object> v = r.sb.view();
        v.put("resize", obj("from", from, "to", to));
        v.put("price", obj("currency", "GBP", "cpu_per_vcpu_hour_busy", 0.038, "memory_per_gb_hour", 0.012,
                "included_disk_gb", 10, "idle_per_hour", idle, "busy_per_hour", busy));
        return v;
    }

    private void postResize(Ctx c, String id) {
        // vcpus 1 to 4, memory_mb 1024 to 8192, at least one; one
        // resize at a time per sandbox (409 resize_busy)
        if (badId(c, id)) {
            return;
        }
        JsonNode b = c.body;
        if (b == null || !b.isObject()) {
            c.validationError("Expected object, received undefined");
            return;
        }
        List<String> u = unknownKeys(b, "vcpus", "memory_mb");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        if (b.size() == 0) {
            c.validationError("Send vcpus, memory_mb or both");
            return;
        }
        if (b.has("vcpus") && (!b.get("vcpus").isIntegralNumber() || b.get("vcpus").asInt() < 1 || b.get("vcpus").asInt() > 4)) {
            c.validationError("vcpus is 1 to 4", "vcpus");
            return;
        }
        if (b.has("memory_mb") && (!b.get("memory_mb").isIntegralNumber() || b.get("memory_mb").asInt() < 1024
                || b.get("memory_mb").asInt() > 8192)) {
            c.validationError("memory_mb is 1024 to 8192", "memory_mb");
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.sb.free) { // the free sandbox keeps its size
            c.answer(FREE_NOT_RESIZABLE);
            return;
        }
        if (!resizeOffered) {
            c.answer(RESIZE_NOT_AVAILABLE);
            return;
        }
        // the sandbox service refuses a size outside the sandbox's own range
        Map<String, Object> rr = r.sb.resizeRange;
        if (rr != null) {
            int lo = (Integer) rr.get("min_memory_mb");
            boolean outV = b.has("vcpus") && (b.get("vcpus").asInt() < (Integer) rr.get("min_vcpus")
                    || b.get("vcpus").asInt() > (Integer) rr.get("max_vcpus"));
            boolean outM = b.has("memory_mb") && (b.get("memory_mb").asInt() < lo
                    || b.get("memory_mb").asInt() > (Integer) rr.get("max_memory_mb")
                    || (b.get("memory_mb").asInt() - lo) % (Integer) rr.get("memory_step_mb") != 0);
            if (outV || outM) {
                c.answer(RESIZE_OUT_OF_RANGE);
                return;
            }
        }
        String wf = "sandbox-resize-" + id;
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(RESIZE_BUSY);
            return;
        }
        if (pendingResize > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingResize;
            pendingResize = 0;
            w.typ = "resize";
            w.onDone = () -> w.value = resized(r, b);
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 200 with the sandbox at its new size once it is resized, or why it failed."));
            return;
        }
        c.send(200, resized(r, b));
    }

    /** The sandbox's rules replaced, and the change's answer (a change of egress rules's 200). */
    private Map<String, Object> egressChanged(Row r, JsonNode policy) {
        r.sb.egress = policy;
        r.sb.egressUpdatedAt = Instant.now().toString();
        return obj("id", r.sb.id, "egress", r.sb.view().get("egress"), "connections_closed", connectionsClosed);
    }

    private void putEgress(Ctx c, String id) {
        // the egress policy (the create's egress rule, the body itself), the live row (404;
        // 409 sandbox_ending while it is being deleted), then the change under the sandbox's one workflow id (409
        // egress_change_busy while one runs): 200 {id, egress, connections_closed}, or 202 while it runs
        if (badId(c, id)) {
            return;
        }
        if (c.body == null) {
            c.validationError("Expected object, received undefined");
            return;
        }
        JsonNode policy = egressPolicy(c, c.body, true);
        if (policy == null) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(EGRESS_ENDING);
            return;
        }
        String wf = "sandbox-egress-rules-" + id;
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(EGRESS_CHANGE_BUSY);
            return;
        }
        Ans failure = !egressChangeOffered ? EGRESS_CHANGE_UNAVAILABLE
                : r.sb.status.equals("suspended") ? EGRESS_SUSPENDED : null;
        if (pendingEgress > 0) {
            Workflow w = new Workflow();
            w.project = c.who.project();
            w.reads = pendingEgress;
            pendingEgress = 0;
            w.typ = "egress";
            w.failure = failure;
            w.onDone = () -> w.value = egressChanged(r, policy);
            workflows.put(wf, w);
            c.send(202, pendingBody(wf, "GET " + requestPath(wf)
                    + " answers 200 with the sandbox's egress rules once they are changed, or why the change failed."));
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, egressChanged(r, policy));
    }

    private void getAuditLog(Ctx c, String id) {
        // the
        // records after since of the kinds asked for, at most limit, scanning at most auditScan records, each record's
        // own text written in as it is
        if (badId(c, id)) {
            return;
        }
        for (String k : c.query.keySet()) {
            if (!k.equals("since") && !k.equals("limit") && !k.equals("kind")) {
                c.validationError("Unrecognized key(s) in object: '" + k + "'");
                return;
            }
        }
        String sinceText = c.query.getOrDefault("since", "0");
        if (!sinceText.matches("^\\d{1,16}$")) {
            c.validationError("since is a whole number: 0, or the next_since of the last answer", "since");
            return;
        }
        String limitText = c.query.getOrDefault("limit", "200");
        if (!limitText.matches("^\\d{1,3}$") || Integer.parseInt(limitText) < 1 || Integer.parseInt(limitText) > 500) {
            c.validationError("limit is a whole number from 1 to 500", "limit");
            return;
        }
        java.util.TreeSet<String> kinds = new java.util.TreeSet<>();
        if (c.query.containsKey("kind")) {
            for (String k : c.query.get("kind").split(",")) {
                if (!k.trim().isEmpty()) {
                    kinds.add(k.trim());
                }
            }
            boolean ok = !kinds.isEmpty() && kinds.size() <= 10;
            for (String k : kinds) {
                ok = ok && k.length() <= 64 && AUDIT_KIND.matcher(k).matches();
            }
            if (!ok) {
                c.validationError("kind is an event kind or a family of kinds (exec, exec.request, file.write, egress, "
                        + "proc, vm.paused), or up to 10 of them comma-separated", "kind");
                return;
            }
        }
        long since = Long.parseLong(sinceText);
        int limit = Integer.parseInt(limitText);
        if (liveRow(id, c.who.project()) == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (pendingAuditLog > 0) {
            pendingAuditLog--;
            c.send(202, pendingBody("sandbox-audit-log-" + id + "-" + since + "-" + limit + "-"
                    + (kinds.isEmpty() ? "all" : "kind-" + String.join("+", kinds)), "Ask again in a moment."));
            return;
        }
        List<AuditRecord> recs = auditLogs.getOrDefault(id, List.of());
        List<String> parts = new ArrayList<>();
        long cursor = since;
        boolean more = false;
        int scanned = 0;
        for (int i = 0; i < recs.size(); i++) {
            AuditRecord rec = recs.get(i);
            if (rec.seq() <= cursor) {
                continue;
            }
            if (scanned >= auditScan) {
                more = true;
                break;
            }
            scanned++;
            cursor = rec.seq();
            boolean match = kinds.isEmpty();
            for (String k : kinds) {
                match = match || (rec.kind() != null && (rec.kind().equals(k) || rec.kind().startsWith(k + ".")));
            }
            if (!match) {
                continue;
            }
            parts.add(rec.text() != null ? rec.text() : new String(json(rec.withheld()), StandardCharsets.UTF_8));
            if (parts.size() >= limit) {
                more = i < recs.size() - 1;
                break;
            }
        }
        String body = "{\"events\":[" + String.join(",", parts) + "],\"next_since\":" + cursor + ",\"more\":" + more + "}";
        if (c.dropAfter || c.replaceAfter != null) {
            c.send(200, obj());
            return;
        }
        write(c.ex, 200, body.getBytes(StandardCharsets.UTF_8), "application/json; charset=utf-8");
    }

    // ------------------------------------------------------------------------------------------------------------
    // a sandbox's lifecycle (the API of 27 Nov 2026: lifecycleView)

    /** 0 (never) to 86400 seconds. */
    static final String IDLE_PAUSE_TEXT = "idle_pause_s is a whole number of seconds from 0 (never) to 86400";

    static boolean idlePauseOk(JsonNode v) {
        return v != null && v.isIntegralNumber() && v.asLong() >= 0 && v.asLong() <= 86400;
    }

    /** One change of each per sandbox at a time. */
    static Ans busy(String code, String message, String wf) {
        return new Ans(409, code, message, "Wait for it (GET " + requestPath(wf) + "), then send yours again.");
    }

    /** A change that ran past redu's wait: kept as a request, read at GET /v1/sandboxes/requests/{wf}. */
    private void pendingChange(Ctx c, String wf, int reads, String typ, Ans failure,
            java.util.function.Supplier<Object> apply, String shows) {
        Workflow w = new Workflow();
        w.project = c.who.project();
        w.reads = reads;
        w.typ = typ;
        w.failure = failure;
        if (failure == null) {
            w.onDone = () -> w.value = apply.get();
        }
        workflows.put(wf, w);
        c.send(202, pendingBody(wf, shows));
    }

    private Map<String, Object> lifecycleView(Row r) {
        FSandbox s = r.sb;
        return obj("id", s.id, "status", s.status, "idle_pause_s", s.idlePauseS, "idle_pause_changeable",
                idlePauseChangeable, "created_at", s.createdAt.toString(), "expires_at", s.expiresAtText(),
                "max_expires_at", s.maxExpiresAtText(), "spend",
                s.spend == null ? 0.0 : s.spend, "max_spend", s.maxSpend, "spend_updated_at", null, "key_spend_cap", null);
    }

    private void getLifecycle(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (pendingLifecycleRead > 0) {
            pendingLifecycleRead--;
            c.send(202, pendingBody("sandbox-get-" + id + "-" + UUID.randomUUID(), "Ask again in a moment."));
            return;
        }
        c.send(200, lifecycleView(r));
    }

    private void putLifecycle(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        // a lifecycle change's body (strict): timeout_s the extend's, max_spend the create's or null, idle_pause_s
        JsonNode b = c.body;
        if (b == null || !b.isObject()) {
            c.validationError("Expected object, received undefined");
            return;
        }
        List<String> u = unknownKeys(b, "timeout_s", "max_spend", "idle_pause_s");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        JsonNode t = b.get("timeout_s");
        String lifeIssue = t == null ? null : lifetimeIssue(t, false); // never 0, no end
        if (lifeIssue != null) {
            c.validationError(lifeIssue, "timeout_s");
            return;
        }
        JsonNode m = b.get("max_spend");
        if (m != null && !m.isNull()) {
            if (!m.isNumber()) {
                c.validationError("Expected number", "max_spend");
                return;
            }
            if (m.asDouble() < 0.1) {
                c.validationError("A spend cap is at least GBP 0.10", "max_spend");
                return;
            }
            if (m.asDouble() > 1000) {
                c.validationError("A spend cap is at most GBP 1000", "max_spend");
                return;
            }
        }
        if (b.has("idle_pause_s") && !idlePauseOk(b.get("idle_pause_s"))) {
            c.validationError(IDLE_PAUSE_TEXT, "idle_pause_s");
            return;
        }
        if (t == null && m == null && !b.has("idle_pause_s")) {
            c.validationError("Send timeout_s, max_spend or both (a field left out stays as it is)");
            return;
        }
        if (b.has("idle_pause_s") && !idlePauseChangeable) {
            c.answer(IDLE_PAUSE_NOT_CHANGEABLE);
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(DELETING);
            return;
        }
        // the free sandbox costs nothing, so no cap to set or lift (max_spend null included)
        if (m != null && r.sb.free) {
            c.answer(FREE_NO_MAX_SPEND);
            return;
        }
        // its lifetime by the extend's finite rule: the account's free sandbox held to its own 30 days, any
        // other to this caller's account's
        Policy pol = policyOf(c.who.project(), r.sb.free);
        if (t != null && lifetimeRefused(c, pol, t.asLong(), r.sb.volumes != null && !r.sb.volumes.isEmpty())) {
            return;
        }
        double spent = r.sb.spend == null ? 0 : r.sb.spend;
        if (m != null && m.isNumber() && m.asDouble() <= spent) {
            c.answer(new Ans(409, MAX_SPEND_BELOW_SPEND.code(), "That max_spend (GBP " + m.asDouble()
                    + ") is not above what the sandbox has cost so far (GBP " + spent
                    + "), so it would be deleted at once. Nothing changed.", MAX_SPEND_BELOW_SPEND.hint()));
            return;
        }
        String wf = "sandbox-lifecycle-" + id; // one change per sandbox at a time
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(busy("lifecycle_busy", "A change of this sandbox's lifecycle is already under way.", wf));
            return;
        }
        Ans failure = nextLifecycleFailure;
        nextLifecycleFailure = null;
        java.util.function.Supplier<Object> apply = () -> {
            FSandbox s = r.sb;
            Map<String, Object> changed = new LinkedHashMap<>();
            if (b.has("idle_pause_s")) {
                int to = b.get("idle_pause_s").asInt();
                changed.put("idle_pause_s", obj("from", s.idlePauseS, "to", to));
                s.idlePauseS = to;
            }
            if (m != null) {
                Double to = m.isNull() ? null : m.asDouble();
                changed.put("max_spend", obj("from", s.maxSpend, "to", to));
                s.maxSpend = to;
            }
            if (t != null) {
                // the extend's own rule: never shorter, never past the caller's longest life; a sandbox with no end
                // keeps it
                Instant from = s.expiresAt;
                if (from == null) {
                    changed.put("expires_at", obj("from", null, "to", null, "capped", false, "extended", false));
                } else {
                    Instant most = pol.maxLifetimeS() == null ? null : s.createdAt.plusSeconds(pol.maxLifetimeS());
                    Instant want = Instant.now().plusSeconds(t.asLong());
                    Instant to = most != null && want.isAfter(most) ? most : want;
                    if (from.isAfter(to)) {
                        to = from;
                    }
                    s.expiresAt = to;
                    changed.put("expires_at", obj("from", from.toString(), "to", to.toString(), "capped",
                            most != null && want.isAfter(most), "extended", to.isAfter(from)));
                }
            }
            Map<String, Object> v = lifecycleView(r);
            v.put("changed", changed);
            return v;
        };
        if (pendingLifecycle > 0) {
            int reads = pendingLifecycle;
            pendingLifecycle = 0;
            pendingChange(c, wf, reads, "lifecycle", failure, apply, "GET " + requestPath(wf) + " answers 200 with the "
                    + "sandbox's lifecycle once the change is made, or why it failed. Do not send another change of it "
                    + "meanwhile (409 lifecycle_busy).");
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, apply.get());
    }

    // ------------------------------------------------------------------------------------------------------------
    // the account's limits and its ended sandboxes

    private void getLimits(Ctx c) {
        if (pendingLimits > 0) {
            pendingLimits--;
            c.send(202, pendingBody("sandbox-limits-" + c.who.project() + "-" + UUID.randomUUID(), "Ask again in a moment."));
            return;
        }
        List<FSandbox> live = new ArrayList<>();
        for (Row r : rows.values()) {
            if (r.project.equals(c.who.project()) && !r.deleted) {
                live.add(r.sb);
            }
        }
        Map<String, Integer> used = new LinkedHashMap<>();
        used.put("sandboxes", live.size());
        used.put("vcpus", live.stream().mapToInt(x -> x.vcpus).sum());
        used.put("memory_mb", live.stream().mapToInt(x -> x.memoryMb).sum());
        used.put("disk_gb", live.stream().mapToInt(x -> x.diskGb).sum());
        Map<String, Integer> available = new LinkedHashMap<>();
        for (String k : used.keySet()) {
            available.put(k, Math.max(0, limitsOf.get(k) - used.get(k)));
        }
        Map<String, Object> byStatus = new LinkedHashMap<>();
        for (String st : List.of("starting", "running", "paused", "suspended")) {
            byStatus.put(st, live.stream().filter(x -> x.status.equals(st)).count());
        }
        long snaps = snapshots.values().stream().filter(x -> x.project.equals(c.who.project())).count();
        Map<String, Object> out = obj("limits", new LinkedHashMap<>(limitsOf), "used", used, "available", available,
                "by_status", byStatus, "snapshots", obj("limit", snapshotLimit, "used", snaps),
                "counted", "Every sandbox of your account that is starting, running, paused or suspended counts against "
                        + "these limits, with its vCPUs, memory and disk; a sandbox that has ended or been deleted does "
                        + "not. A sandbox asleep (idle_pause_s) still counts.",
                "raise", "To raise a limit, write to support@redu.cloud with your account's email and the limits you need.");
        if (lifetimes) { // the limits read (1 Dec 2026): freeSandboxView
            Policy p = policyOf(c.who.project(), false);
            out.put("max_lifetime_s", p.maxTimeoutS());
            out.put("no_end", p.noEnd().equals("yes"));
            out.put("free_sandbox", freeSandboxView(c.who.project()));
        }
        c.send(200, out);
    }

    /** A sandbox of the project that ended agoMs ago, as redu's record keeps it, with these fields over the defaults. */
    synchronized Map<String, Object> addEnded(String project, Map<String, Object> extra, long agoMs) {
        Instant end = Instant.now().minusMillis(agoMs);
        Map<String, Object> v = obj("id", UUID.randomUUID().toString(), "name", null, "template", "ubuntu-node", "status",
                "ended", "vcpus", 1, "memory_mb", 1024, "disk_gb", 4, "created_at", end.minusSeconds(3600).toString(),
                "ended_at", end.toString(), "end_reason", "deleted", "spend", 0.01, "max_spend", null, "readable_until",
                end.plusSeconds(7 * 86400).toString());
        if (extra != null) {
            v.putAll(extra);
        }
        ended.put((String) v.get("id"), new EndedRow(project, v));
        return v;
    }

    /** A next_cursor: the last ended sandbox of a page. */
    static String endedCursor(Map<String, Object> v) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((v.get("ended_at") + "|" + v.get("id")).getBytes(StandardCharsets.UTF_8));
    }

    private void listEnded(Ctx c) {
        String lt = c.query.get("limit");
        if (lt != null && (!lt.matches("^\\d{1,3}$") || Integer.parseInt(lt) < 1 || Integer.parseInt(lt) > 100)) {
            c.validationError("limit is a whole number from 1 to 100", "limit");
            return;
        }
        int limit = lt == null ? 50 : Integer.parseInt(lt);
        // newest end first; a cursor names the last sandbox of the page before
        List<Map<String, Object>> all = new ArrayList<>();
        for (EndedRow e : ended.values()) {
            if (e.project().equals(c.who.project())) {
                all.add(e.view());
            }
        }
        all.sort((a, b) -> {
            int byEnd = String.valueOf(b.get("ended_at")).compareTo(String.valueOf(a.get("ended_at")));
            return byEnd != 0 ? byEnd : String.valueOf(b.get("id")).compareTo(String.valueOf(a.get("id")));
        });
        int start = 0;
        String cursor = c.query.get("cursor");
        if (cursor != null) {
            int i = -1;
            for (int k = 0; k < all.size(); k++) {
                if (endedCursor(all.get(k)).equals(cursor)) {
                    i = k;
                }
            }
            if (i < 0) {
                c.validationError("cursor is the next_cursor of the last page of GET /v1/sandboxes?state=ended", "cursor");
                return;
            }
            start = i + 1;
        }
        List<Map<String, Object>> page = all.subList(Math.min(start, all.size()), Math.min(start + limit, all.size()));
        boolean more = all.size() > start + limit;
        c.send(200, obj("sandboxes", new ArrayList<>(page), "next_cursor",
                more && !page.isEmpty() ? endedCursor(page.get(page.size() - 1)) : null));
    }

    // ------------------------------------------------------------------------------------------------------------
    // templates built from container images (a template build and the routes after it)

    static final Pattern BUILD_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$");
    static final Pattern IMAGE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._\\-/:]*(@sha256:[0-9a-f]{64})?$");

    private void postBuild(Ctx c) {
        // a template build's body (strict)
        JsonNode b = c.body;
        if (b == null || !b.isObject()) {
            c.validationError("Expected object, received undefined");
            return;
        }
        List<String> u = unknownKeys(b, "name", "image", "vcpus", "memory_mb", "disk_gb", "registry_auth");
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return;
        }
        if (!b.path("name").isTextual() || !BUILD_NAME.matcher(b.get("name").asText()).matches()) {
            c.validationError("name is 1 to 100 letters, digits, '.', '_' and '-', starting with a letter or a digit",
                    "name");
            return;
        }
        String image = b.path("image").asText("");
        if (!b.path("image").isTextual() || image.length() > 512 || !IMAGE.matcher(image).matches()
                || image.contains("..")) {
            c.validationError("image is a container image reference, such as python:3.12, ghcr.io/owner/app:1.0 or one "
                    + "with @sha256:<digest>; registry credentials go in registry_auth, never in image", "image");
            return;
        }
        if (b.has("vcpus") && (!b.get("vcpus").isIntegralNumber() || b.get("vcpus").asInt() < 1 || b.get("vcpus").asInt() > 4)) {
            c.validationError("vcpus is 1 to 4", "vcpus");
            return;
        }
        if (b.has("memory_mb") && (!b.get("memory_mb").isIntegralNumber()
                || !List.of(1024, 2048, 4096, 8192).contains(b.get("memory_mb").asInt()))) {
            c.validationError("memory_mb is one of 1024, 2048, 4096, 8192", "memory_mb");
            return;
        }
        if (b.has("disk_gb") && (!b.get("disk_gb").isIntegralNumber() || b.get("disk_gb").asInt() < 1
                || b.get("disk_gb").asInt() > 10)) {
            c.validationError("disk_gb is 1 to 10", "disk_gb");
            return;
        }
        if (b.has("registry_auth")) {
            // never echoed: the refusal names the field, not what was in it
            JsonNode ra = b.get("registry_auth");
            boolean ok = ra.isObject() && unknownKeys(ra, "username", "password").isEmpty();
            for (String k : List.of("username", "password")) {
                ok = ok && ra.path(k).isTextual() && !ra.get(k).asText().isEmpty() && ra.get(k).asText().length() <= 4096;
            }
            if (!ok) {
                c.validationError("registry_auth is { username, password }, each 1 to 4096 characters", "registry_auth");
                return;
            }
        }
        // one build at a time per account, and a name the account has once
        String project = c.who.project();
        for (FBuild x : builds.values()) {
            if (x.project.equals(project) && BUILD_ACTIVE.contains(x.status)) {
                c.answer(TEMPLATE_BUILD_IN_PROGRESS);
                return;
            }
        }
        for (FTemplate t : privateTemplates.values()) {
            if (t.project.equals(project) && t.name.equals(b.get("name").asText())) {
                c.answer(TEMPLATE_NAME_TAKEN);
                return;
            }
        }
        Ans failure = nextBuildFailure;
        nextBuildFailure = null;
        String wf = "sandbox-template-build-" + UUID.randomUUID();
        java.util.function.Supplier<Object> accept = () -> {
            FBuild x = new FBuild();
            x.project = project;
            x.name = b.get("name").asText();
            x.image = image;
            x.vcpus = b.has("vcpus") ? Integer.valueOf(b.get("vcpus").asInt()) : null;
            x.memoryMb = b.has("memory_mb") ? b.get("memory_mb").asInt() : 1024;
            x.diskGb = b.has("disk_gb") ? Integer.valueOf(b.get("disk_gb").asInt()) : null;
            builds.put(x.id, x);
            return x.view(false);
        };
        if (pendingBuild > 0) {
            int reads = pendingBuild;
            pendingBuild = 0;
            pendingChange(c, wf, reads, "", failure, accept, "GET " + requestPath(wf) + " answers 201 with the build "
                    + "once the platform has accepted it, or why it did not. GET /v1/sandboxes/templates/builds lists it "
                    + "then.");
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(201, accept.get());
    }

    /** A build ends: done, with a template of its account's (a create can name it by its id or its name), or failed. */
    synchronized FBuild finishBuild(String buildId, String status) {
        return finishBuildLocked(buildId, status);
    }

    private FBuild finishBuildLocked(String buildId, String status) {
        FBuild b = builds.get(buildId);
        String now = Instant.now().toString();
        b.status = status;
        if (b.startedAt == null) {
            b.startedAt = now;
        }
        if (status.equals("registering")) {
            b.log.append("pulling\nunpacking\nbuilding\nuploading\nregistering\n");
            return b;
        }
        b.finishedAt = now;
        if (status.equals("done")) {
            b.templateId = UUID.randomUUID().toString();
            b.digest = "sha256:" + "a".repeat(64);
            b.sizeBytes = 536_870_912L;
            FTemplate t = new FTemplate();
            t.project = b.project;
            t.name = b.name;
            privateTemplates.put(b.templateId, t);
            templates.add(obj("id", b.templateId, "name", b.name, "vcpus", b.vcpus == null ? 1 : b.vcpus, "memory_mb",
                    b.memoryMb == null ? 1024 : b.memoryMb, "disk_gb", b.diskGb == null ? 4 : b.diskGb));
            b.log.append("pulling\nunpacking\nbuilding\nuploading\nregistering\ndone\n");
        } else {
            b.error = "The image could not be pulled: no such image.";
            b.log.append("pulling\nfailed\n");
        }
        return b;
    }

    private void getBuilds(Ctx c) {
        List<Object> out = new ArrayList<>();
        for (FBuild b : builds.values()) {
            if (b.project.equals(c.who.project())) {
                out.add(0, b.view(false)); // newest first
            }
        }
        c.send(200, obj("builds", out));
    }

    private boolean badBuildId(Ctx c, String buildId) {
        if (!UUID_RE.matcher(buildId).matches()) {
            c.validationError("A build id is a UUID (see GET /v1/sandboxes/templates/builds)", "build_id");
            return true;
        }
        return false;
    }

    private void getBuild(Ctx c, String buildId) {
        if (badBuildId(c, buildId)) {
            return;
        }
        FBuild b = builds.get(buildId);
        if (b == null || !b.project.equals(c.who.project())) {
            c.answer(TEMPLATE_BUILD_NOT_FOUND);
            return;
        }
        if (finishBuildsOnRead && BUILD_ACTIVE.contains(b.status) && !b.status.equals("registering")) {
            finishBuildLocked(buildId, "done");
        }
        c.send(200, b.view(true));
    }

    private void deleteBuild(Ctx c, String buildId) {
        if (badBuildId(c, buildId) || !emptyBodyOrRefuse(c)) {
            return;
        }
        FBuild b = builds.get(buildId);
        if (b == null || !b.project.equals(c.who.project())) {
            c.answer(TEMPLATE_BUILD_NOT_FOUND);
            return;
        }
        if (b.status.equals("registering")) {
            c.send(202, obj("id", buildId, "status", "finishing", "message", "The build was registering its template, "
                    + "which a cancel no longer stops: it will be done in a moment, and its template is billed as stored "
                    + "data until you delete it.", "hint", "Read it at GET /v1/sandboxes/templates/builds/:build_id, then "
                    + "delete its template with DELETE /v1/sandboxes/templates/:template_id."));
            return;
        }
        if (BUILD_ACTIVE.contains(b.status)) {
            b.cancelRequested = true;
            c.send(202, obj("id", buildId, "status", "cancelling", "message", "The build stops at its next step and "
                    + "cleans up after itself; it then reads failed. Delete it again to forget it."));
            return;
        }
        builds.remove(buildId);
        c.send(204, null);
    }

    private void deletePrivateTemplate(Ctx c, String templateId) {
        if (!UUID_RE.matcher(templateId).matches()) {
            c.validationError("A template id is a UUID: the template_id of one of your builds (see GET "
                    + "/v1/sandboxes/templates/builds)", "template_id");
            return;
        }
        if (!emptyBodyOrRefuse(c)) {
            return;
        }
        FTemplate t = privateTemplates.get(templateId);
        if (t == null || !t.project.equals(c.who.project())) {
            c.answer(PRIVATE_TEMPLATE_NOT_FOUND);
            return;
        }
        Ans failure = t.snapshots.isEmpty() ? null : TEMPLATE_IN_USE.withExtra(obj("snapshots", new ArrayList<>(t.snapshots)));
        java.util.function.Supplier<Object> del = () -> {
            privateTemplates.remove(templateId);
            templates.removeIf(x -> templateId.equals(x.get("id")));
            return null;
        };
        String wf = "sandbox-template-delete-" + templateId + "-" + UUID.randomUUID();
        if (pendingTemplateDelete > 0) {
            int reads = pendingTemplateDelete;
            pendingTemplateDelete = 0;
            pendingChange(c, wf, reads, "", failure, del, "GET " + requestPath(wf)
                    + " answers 204 once the template is gone, or why the delete failed.");
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        del.get();
        c.send(204, null);
    }

    // ------------------------------------------------------------------------------------------------------------
    // secrets bound to hosts

    /** A list of secrets as the platform takes it: their names and hosts (never a value), or why it was refused. */
    record SecretsCheck(List<Map<String, Object>> secrets, String message, List<Object> path) {
        static SecretsCheck refused(String message, Object... path) {
            return new SecretsCheck(null, message, Arrays.asList(path));
        }
    }

    static final Pattern SECRET_NAME = Pattern.compile("^[A-Z_][A-Z0-9_]{0,63}$");
    static final Pattern SECRET_VALUE = Pattern.compile("^[\\x20-\\x7e]{1,8192}$");
    static final Pattern HOST_NAME = Pattern.compile(
            "^(?=.{1,253}$)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");

    /** At most 16, each name once; allowEmpty for PUT (where [] removes them). A refusal never echoes a value. */
    static SecretsCheck checkSecrets(JsonNode raw, boolean allowEmpty) {
        if (raw == null || !raw.isArray()) {
            return SecretsCheck.refused("Expected array");
        }
        if (!allowEmpty && raw.isEmpty()) {
            return SecretsCheck.refused("secrets lists at least one secret, or is left out");
        }
        if (raw.size() > 16) {
            return SecretsCheck.refused("At most 16 secrets");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < raw.size(); i++) {
            JsonNode x = raw.get(i);
            if (!x.isObject() || !unknownKeys(x, "name", "value", "hosts").isEmpty()) {
                return SecretsCheck.refused("A secret is { name, value, hosts }", i);
            }
            if (!x.path("name").isTextual() || !SECRET_NAME.matcher(x.get("name").asText()).matches()) {
                return SecretsCheck.refused("A secret's name is an env variable name: capitals, digits and _, not "
                        + "starting with a digit, at most 64", i, "name");
            }
            if (!x.path("value").isTextual() || !SECRET_VALUE.matcher(x.get("value").asText()).matches()) {
                return SecretsCheck.refused("A secret's value is 1 to 8192 printable ASCII characters (it goes into a "
                        + "request header)", i, "value");
            }
            List<String> hosts = new ArrayList<>();
            if (x.path("hosts").isArray()) {
                for (JsonNode h : x.get("hosts")) {
                    String v = h.isTextual() ? h.asText().trim().toLowerCase(java.util.Locale.ROOT) : "";
                    hosts.add(v.endsWith(".") ? v.substring(0, v.length() - 1) : v);
                }
            }
            if (hosts.isEmpty() || hosts.size() > 16) {
                return SecretsCheck.refused("A secret lists 1 to 16 hosts", i, "hosts");
            }
            for (String h : hosts) {
                if (!HOST_NAME.matcher(h).matches() || h.matches("^[\\d.]+$")) {
                    return SecretsCheck.refused("A secret's host is a host name such as api.anthropic.com: no wildcards",
                            i, "hosts");
                }
            }
            String name = x.get("name").asText();
            if (!seen.add(name)) {
                return SecretsCheck.refused("Each secret's name may be given once", i, "name");
            }
            out.add(obj("name", name, "hosts", new ArrayList<>(new java.util.LinkedHashSet<>(hosts))));
        }
        return new SecretsCheck(out, null, List.of());
    }

    private void changeSecrets(Ctx c, String id, String method) {
        if (badId(c, id)) {
            return;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        if (method.equals("PUT")) {
            JsonNode b = c.body;
            if (b == null || !b.isObject()) {
                c.validationError("Required", "secrets");
                return;
            }
            List<String> u = unknownKeys(b, "secrets");
            if (!u.isEmpty()) {
                c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
                return;
            }
            SecretsCheck v = checkSecrets(b.get("secrets"), true);
            if (v.message() != null) {
                c.validationError(v.message(), at(new String[] {"secrets"}, v.path().toArray()));
                return;
            }
            list = v.secrets();
        } else if (!emptyBodyOrRefuse(c)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(NOT_RUNNING);
            return;
        }
        String wf = "sandbox-secrets-" + id;
        Workflow running = workflows.get(wf);
        if (running != null && running.reads > 0) {
            c.answer(busy("secrets_change_busy", "A change of this sandbox's secrets is already under way.", wf));
            return;
        }
        Ans failure = nextSecretsFailure;
        nextSecretsFailure = null;
        final List<Map<String, Object>> names = list;
        java.util.function.Supplier<Object> apply = () -> { // the names and hosts only: a value is never shown back
            r.sb.secrets = names;
            return obj("id", id, "secrets", names);
        };
        if (pendingSecrets > 0) {
            int reads = pendingSecrets;
            pendingSecrets = 0;
            pendingChange(c, wf, reads, "secrets", failure, apply, "GET " + requestPath(wf) + " answers 200 with the "
                    + "sandbox's secrets (names and hosts) once they are changed, or why the change failed. Do not send "
                    + "another change of them meanwhile (409 secrets_change_busy).");
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, apply.get());
    }

    // ------------------------------------------------------------------------------------------------------------
    // SSH and the sessions through the platform

    private Map<String, Object> sshView(Row r) {
        String id = r.sb.id;
        FSsh ssh = r.ssh == null ? new FSsh() : r.ssh;
        List<Object> keys = new ArrayList<>();
        ssh.keys.forEach(k -> keys.add(new LinkedHashMap<>(k)));
        return obj("id", id, "server", ssh.server, "keys", keys, "host_keys", List.of(obj("type", "ssh-ed25519",
                "fingerprint", "SHA256:" + "H".repeat(43), "key", HOST_KEY)), "known_hosts", List.of(id + " " + HOST_KEY),
                "connect", obj("user", "root", "host_key_alias", id, "ssh", "ssh -a -x " + id, "ssh_config",
                        "Host " + id + "\n  User root\n  HostKeyAlias " + id + "\n", "note", SSH_CONNECT_NOTE));
    }

    private void getSsh(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (!streams) {
            c.answer(SSH_UNAVAILABLE);
            return;
        }
        if (pendingSshRead > 0) {
            pendingSshRead--;
            c.send(202, pendingBody("sandbox-ssh-get-" + id + "-" + UUID.randomUUID(), "Ask again in a moment."));
            return;
        }
        c.send(200, sshView(r));
    }

    /** One line of a .pub file: its type, SHA256 fingerprint (as ssh-keygen -lf) and comment; null when it is not one. */
    static Map<String, Object> parsePublicKey(JsonNode line) {
        if (line == null || !line.isTextual()) {
            return null;
        }
        Matcher m = Pattern.compile("^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(?:256|384|521)|sk-ssh-ed25519@openssh\\.com"
                + "|sk-ecdsa-sha2-nistp256@openssh\\.com) +([A-Za-z0-9+/]+={0,3})(?: +(.*))?$").matcher(line.asText().trim());
        if (!m.matches()) {
            return null;
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(m.group(2));
            String fp = "SHA256:" + Base64.getEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob));
            return obj("type", m.group(1), "fingerprint", fp, "comment", m.group(3) == null ? "" : m.group(3));
        } catch (IllegalArgumentException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    private void changeSshKeys(Ctx c, String id, String method) {
        if (badId(c, id)) {
            return;
        }
        Map<String, Object> add = null;
        String remove = null;
        boolean all = false;
        if (method.equals("POST")) {
            // one line of a .pub file; a refusal never echoes the line
            JsonNode b = c.body;
            if (b == null || !b.isObject()) {
                c.validationError("key is one public key: the one line of a .pub file", "key");
                return;
            }
            List<String> u = unknownKeys(b, "key");
            if (!u.isEmpty()) {
                c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
                return;
            }
            add = parsePublicKey(b.get("key"));
            if (add == null) {
                c.validationError("key is one public key: the one line of a .pub file, such as ssh-ed25519 AAAA... "
                        + "me@laptop", "key");
                return;
            }
        } else {
            // fingerprint=SHA256:... or all=true, exactly one
            if (!emptyBodyOrRefuse(c)) {
                return;
            }
            for (String k : c.query.keySet()) {
                if (!k.equals("fingerprint") && !k.equals("all")) {
                    c.validationError("Unrecognized key(s) in object: '" + k + "'");
                    return;
                }
            }
            String fp = c.query.get("fingerprint");
            String a = c.query.get("all");
            if ((fp == null) == (a == null)) {
                c.validationError("Send fingerprint=SHA256:... to remove one key, or all=true to remove every key");
                return;
            }
            if (a != null && !a.equals("true")) {
                c.validationError("all=true removes every key", "all");
                return;
            }
            if (fp != null) {
                String f = fp.replace(' ', '+');
                if (!f.matches("^SHA256:[A-Za-z0-9+/]{43}$")) {
                    c.validationError("fingerprint is a key's SHA256 fingerprint (SHA256: and 43 characters), as GET "
                            + "/v1/sandboxes/:id/ssh lists it", "fingerprint");
                    return;
                }
                remove = f;
            }
            all = a != null;
        }
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(NOT_RUNNING);
            return;
        }
        if (add != null && !streams) {
            c.answer(SSH_UNAVAILABLE);
            return;
        }
        String wf = (all ? "sandbox-ssh-revoke-" : "sandbox-ssh-keys-") + id;
        Workflow running = workflows.get(wf);
        if (!all && running != null && running.reads > 0) {
            c.answer(busy("ssh_keys_busy", "A change of this sandbox's SSH keys is already under way.", wf));
            return;
        }
        Ans failure = nextSshFailure;
        nextSshFailure = null;
        final Map<String, Object> added = add;
        final String removed = remove;
        java.util.function.Supplier<Object> apply = () -> {
            if (r.ssh == null) {
                r.ssh = new FSsh();
            }
            FSsh ssh = r.ssh;
            if (added != null) {
                if (ssh.keys.stream().noneMatch(k -> k.get("fingerprint").equals(added.get("fingerprint")))) {
                    ssh.keys.add(added);
                }
                ssh.server = "running";
            } else if (removed != null) {
                ssh.keys.removeIf(k -> k.get("fingerprint").equals(removed));
                if (ssh.keys.isEmpty()) {
                    ssh.server = "stopped";
                }
            } else {
                ssh.keys.clear();
                ssh.server = "stopped";
                openSessions.removeIf(x -> x.sandbox().equals(id) && x.kind().equals("ssh"));
            }
            return sshView(r);
        };
        if (pendingSsh > 0) {
            int reads = pendingSsh;
            pendingSsh = 0;
            pendingChange(c, wf, reads, "ssh", failure, apply, "GET " + requestPath(wf) + " answers 200 with the "
                    + "sandbox's SSH once its keys are changed, or why the change failed. Do not send another change of "
                    + "them meanwhile (409 ssh_keys_busy).");
            return;
        }
        if (failure != null) {
            c.answer(failure);
            return;
        }
        c.send(200, apply.get());
    }

    private void postSsh(Ctx c, String id) {
        if (badId(c, id)) {
            return;
        }
        // idle_timeout_s 60 to 3600 (strict; no body is fine)
        if (badStreamBody(c, "idle_timeout_s")) {
            return;
        }
        c.ex.getResponseHeaders().set("Cache-Control", "no-store");
        Row r = liveRow(id, c.who.project());
        if (r == null) {
            c.answer(NOT_FOUND);
            return;
        }
        if (r.deleting) {
            c.answer(NOT_RUNNING);
            return;
        }
        if (!streams) {
            c.answer(SSH_UNAVAILABLE);
            return;
        }
        openStream(c, id, "ssh");
    }

    /** Strict, no body is fine. True after answering 400. */
    private boolean badStreamBody(Ctx c, String... allowed) {
        JsonNode b = c.body;
        if (b == null) {
            return false;
        }
        if (!b.isObject()) {
            c.validationError("Expected object");
            return true;
        }
        List<String> u = unknownKeys(b, allowed);
        if (!u.isEmpty()) {
            c.validationError("Unrecognized key(s) in object: " + String.join(", ", u));
            return true;
        }
        for (String k : List.of("cols", "rows")) {
            JsonNode v = b.get(k);
            if (v != null && (!v.isIntegralNumber() || v.asInt() < 1 || v.asInt() > 1000)) {
                c.validationError(k + " is 1 to 1000", k);
                return true;
            }
        }
        JsonNode t = b.get("idle_timeout_s");
        if (t != null && (!t.isIntegralNumber() || t.asInt() < 60 || t.asInt() > 3600)) {
            c.validationError("idle_timeout_s is 60 to 3600 seconds", "idle_timeout_s");
            return true;
        }
        return false;
    }

    /**
     * A session through the platform's websocket, its one-time token answered once (no-store), or
     * a 202 that says to open it again (the token is not kept for later).
     */
    private void openStream(Ctx c, String id, String kind) {
        c.ex.getResponseHeaders().set("Cache-Control", "no-store");
        String wf = "sandbox-stream-" + kind + "-" + id + "-" + UUID.randomUUID();
        if (pendingSessions > 0) {
            pendingSessions--;
            c.send(202, obj("status", "pending", "workflow_id", wf, "message", "Its token is good for a minute and "
                    + "opens one session, so it is not kept for you: open it again in a moment (POST /v1/sandboxes/" + id
                    + "/" + kind + " again). A suspended sandbox is woken first, which can take a minute or two."));
            return;
        }
        String token = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        sessionTokens.add(token);
        openSessions.add(new OpenSession(id, token, kind));
        // the platform's own protocol names, placeholders here
        String protocol = "fake." + kind + ".v1";
        String sessionId = UUID.randomUUID().toString();
        String url = "wss://streams.example.test/v1/sessions/" + sessionId;
        Map<String, Object> v = obj("id", id, "kind", "websocket", "session_id", sessionId, "url", url, "token", token,
                "protocol", protocol, "subprotocols", List.of(protocol, "fake.token." + token), "expires_at",
                Instant.now().plusSeconds(60).toString(), "idle_timeout_s",
                c.body != null && c.body.has("idle_timeout_s") ? c.body.get("idle_timeout_s").asInt() : 900);
        if (kind.equals("terminal")) {
            v.put("note", STREAM_TERMINAL_NOTE);
        } else {
            v.put("user", "root");
            v.put("host_key_alias", id);
            v.put("known_hosts", List.of(id + " " + HOST_KEY));
            v.put("ssh", "ssh -a -x -o HostKeyAlias=" + id + " -o ProxyCommand=\"websocat --binary --protocol " + protocol
                    + " -H='Authorization: Bearer " + token + "' " + url + "\" root@" + id);
            v.put("note", STREAM_SSH_NOTE);
        }
        c.send(201, v);
    }
}

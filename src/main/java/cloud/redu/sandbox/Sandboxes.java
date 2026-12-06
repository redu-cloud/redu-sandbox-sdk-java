package cloud.redu.sandbox;

import cloud.redu.sandbox.Transport.Answer;
import cloud.redu.sandbox.Transport.Payload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every /v1/sandboxes route, answered as the redu API answers it. Where sandboxes are not available for an account,
 * every route answers it 403 sandboxes_not_available.
 *
 * <p>Every method throws {@link ReduException} for a refusal or a failure of redu's, and
 * {@link IllegalArgumentException} for an input it refuses before sending anything (an empty id, a relative file
 * path, a file too large to write).
 *
 * <p>Extend, pause, suspend, resume, files and background commands need the redu API version that adds them; an API
 * from before answers them 404 not_found. So do snapshots, forks, egress rules and the connection log (the version
 * after it): an API from before answers their routes 404 not_found, and refuses a create's snapshot or egress with
 * 400 validation_error. So do the resize and the audit log (the version after that), and an API from before refuses
 * a create's size, network and volumes. So does a change of egress rules (21 Nov 2026). A sandbox's lifecycle, the
 * account's limits, ended sandboxes, templates built from container images, secrets, SSH and the terminal over the
 * platform's websocket need the API version of 27 Nov 2026: an API from before answers their routes 404 not_found,
 * and refuses a create's idlePauseS or secrets with 400 validation_error. A sandbox with no end ({@link #NO_END}),
 * the account's free sandbox ({@link CreateSandboxInput#free}) and the limits' maxLifetimeS, noEnd and freeSandbox
 * need the API version of 1 Dec 2026: an API from before refuses timeout_s 0 and free with 400 validation_error, and
 * its limits leave the three out.
 *
 * <p>No error of this client ever carries a secret's value, registry credentials, a terminal's password or a session's
 * token.
 */
public final class Sandboxes {
    /**
     * The lifetime that asks for a sandbox with NO END: timeout_s 0, at a create ({@link CreateSandboxInput#timeoutS})
     * or an extend ({@link #extend(String, int)}) only, where {@link SandboxLimits#noEnd()} is true. Such a sandbox runs
     * until it is deleted (or its spend cap, its API key's monthly cap or a suspended account ends it), and every read
     * shows its expiresAt and maxExpiresAt as null.
     */
    public static final int NO_END = 0;

    /** The longest wait {@link #getCommand} takes: 20 s. */
    public static final int COMMAND_WAIT_MAX_MS = 20000;
    /** The most one file read answers with: 8 MiB. A longer file is read in ranges. */
    public static final long FILE_READ_MAX_BYTES = 8L << 20;
    /** The largest file {@link #writeFile} sends: 12 MiB less 64 KiB (12517376 bytes), as the API takes it. */
    public static final int FILE_WRITE_MAX_BYTES = (12 << 20) - (64 << 10);

    /** The signals {@link #stopCommand} sends. TERM is the default. */
    public static final String SIGNAL_TERM = "TERM";
    public static final String SIGNAL_KILL = "KILL";
    public static final String SIGNAL_INT = "INT";
    public static final String SIGNAL_HUP = "HUP";
    public static final String SIGNAL_QUIT = "QUIT";
    public static final String SIGNAL_USR1 = "USR1";
    public static final String SIGNAL_USR2 = "USR2";

    /** The most volumes a create attaches. redu checks it. */
    public static final int VOLUMES_MAX = 2;

    /**
     * The memory sizes a create or a template build may ask, in MB: 1024 is the smallest.
     * redu checks them.
     */
    public static final List<Integer> SANDBOX_MEMORY_MB = List.of(1024, 2048, 4096, 8192);

    /** The most ended sandboxes one page of {@link #listEnded} answers; 50 when no limit is asked. */
    public static final int ENDED_PAGE_MAX_LIMIT = 100;

    /**
     * How many requests {@link #openSsh} and a terminal over the platform's websocket ({@link #openTerminal}) send in
     * all when redu answers 202: a session's token is good for a minute and opens one session, so redu keeps none for
     * later and says to open it again.
     */
    public static final int SESSION_OPEN_ATTEMPTS = 3;

    private static final Set<String> SIGNALS = Set.of(SIGNAL_TERM, SIGNAL_KILL, SIGNAL_INT, SIGNAL_HUP, SIGNAL_QUIT,
            SIGNAL_USR1, SIGNAL_USR2);

    /**
     * The codes the sandbox routes answer a failure of their own with (with the bind layer's refusals of a name, the
     * terminal's refusals, and those of extend, the state changes, files, background commands, snapshots and forks). A
     * 5xx with one of these is redu's answer about the request; a 5xx without one (a proxy's page, a gateway timeout)
     * says nothing about it.
     */
    static final Set<String> SANDBOX_ANSWER_CODES = Set.of(
            "sandboxes_not_available", "sandbox_not_found", "template_not_found", "template_unavailable",
            "sandbox_not_running", "sandbox_deleting", "quota_exceeded", "sandbox_busy", "invalid_request",
            "sandboxes_unavailable", "exec_outcome_unknown", "exec_not_started", "exec_result_lost",
            "sandbox_not_public", "address_quota_exceeded", "sandbox_ending", "name_in_use",
            "sandbox_request_failed", "DOMAIN_TAKEN", "DOMAIN_UNVERIFIED", "TARGET_NOT_ALLOWED",
            "domain_check_failed", "terminal_busy", "terminal_download_failed", "terminal_checksum_mismatch",
            "terminal_port_in_use", "terminal_unsupported", "terminal_not_started",
            "sandbox_suspended", "sandbox_cannot_suspend", "sandbox_resume_unavailable", "sandbox_state_busy",
            "max_spend_reached", "file_not_found", "file_too_large", "range_not_satisfiable", "command_not_found",
            SandboxErrorCodes.SNAPSHOT_NOT_FOUND, SandboxErrorCodes.SNAPSHOT_LIMIT_REACHED,
            SandboxErrorCodes.SANDBOX_BUSY_FOR_SNAPSHOT, SandboxErrorCodes.SNAPSHOT_NOT_POSSIBLE,
            SandboxErrorCodes.SNAPSHOT_IN_PROGRESS, SandboxErrorCodes.SNAPSHOT_NOT_TAKEN,
            SandboxErrorCodes.SNAPSHOT_OUTCOME_UNKNOWN, SandboxErrorCodes.SNAPSHOT_UNAVAILABLE,
            SandboxErrorCodes.SNAPSHOT_SERVER_UNAVAILABLE, SandboxErrorCodes.SNAPSHOT_DELETING,
            SandboxErrorCodes.FORK_NOT_NOW, SandboxErrorCodes.FORK_UNSUPPORTED, SandboxErrorCodes.FORK_NO_ROOM,
            // a create's size and network, a resize, the event logs (connections and audit), and the refusals redu has
            // for volumes and for groups
            SandboxErrorCodes.SIZE_UNSUPPORTED, SandboxErrorCodes.NETWORK_NOT_FOUND, SandboxErrorCodes.NETWORK_UNUSABLE,
            SandboxErrorCodes.RESIZE_NOT_AVAILABLE, SandboxErrorCodes.RESIZE_OUT_OF_RANGE,
            SandboxErrorCodes.RESIZE_REFUSED, SandboxErrorCodes.RESIZE_BUSY, SandboxErrorCodes.RESIZE_LIMIT_REACHED,
            SandboxErrorCodes.RESIZE_FAILED, SandboxErrorCodes.RESIZE_INCOMPLETE,
            SandboxErrorCodes.RESIZE_OUTCOME_UNKNOWN, SandboxErrorCodes.EVENT_LOG_UNREADABLE,
            SandboxErrorCodes.TOO_MANY_LOG_READS, SandboxErrorCodes.VOLUME_NOT_FOUND, SandboxErrorCodes.VOLUME_IN_USE,
            SandboxErrorCodes.VOLUME_NOT_AVAILABLE, SandboxErrorCodes.VOLUME_UNSUPPORTED,
            SandboxErrorCodes.TOO_MANY_VOLUMES, SandboxErrorCodes.VOLUMES_UNAVAILABLE,
            SandboxErrorCodes.VOLUME_ATTACH_FAILED, SandboxErrorCodes.SANDBOX_HAS_VOLUMES,
            "security_group_quota_exceeded", SandboxErrorCodes.COMMAND_STOP_UNCONFIRMED,
            // a change of a running sandbox's egress rules: a 502 egress_change_outcome_unknown is how it ended
            SandboxErrorCodes.EGRESS_CHANGE_UNAVAILABLE, SandboxErrorCodes.EGRESS_CHANGE_UNSUPPORTED,
            SandboxErrorCodes.EGRESS_CHANGE_BUSY, SandboxErrorCodes.EGRESS_CHANGE_OUTCOME_UNKNOWN,
            SandboxErrorCodes.EGRESS_NOT_FILTERED, SandboxErrorCodes.EGRESS_RULES_REFUSED,
            SandboxErrorCodes.SANDBOX_CHANGING,
            // a sandbox's lifecycle and the account's caps: idle_pause_outcome_unknown is a 502 and usage_not_current
            // a 503, which without them here would be read again as a lost answer
            SandboxErrorCodes.LIFECYCLE_BUSY, SandboxErrorCodes.IDLE_PAUSE_NOT_CHANGEABLE,
            SandboxErrorCodes.IDLE_PAUSE_CHANGE_UNSUPPORTED, SandboxErrorCodes.IDLE_PAUSE_OUTCOME_UNKNOWN,
            SandboxErrorCodes.MAX_SPEND_BELOW_SPEND, SandboxErrorCodes.USAGE_NOT_CURRENT,
            SandboxErrorCodes.SPEND_CAP_REACHED,
            // templates built from container images
            SandboxErrorCodes.TEMPLATE_BUILD_IN_PROGRESS, SandboxErrorCodes.TEMPLATE_BUILD_NOT_FOUND,
            SandboxErrorCodes.TEMPLATE_BUILD_RATE_LIMITED, SandboxErrorCodes.TEMPLATE_BUILD_REFUSED,
            SandboxErrorCodes.TEMPLATE_BUILDS_UNAVAILABLE, SandboxErrorCodes.TEMPLATE_IN_USE,
            SandboxErrorCodes.TEMPLATE_LIMIT_REACHED, SandboxErrorCodes.TEMPLATE_NAME_TAKEN,
            // secrets bound to hosts: two of them are 502s
            SandboxErrorCodes.SECRETS_CHANGE_BUSY, SandboxErrorCodes.SECRETS_UNAVAILABLE,
            SandboxErrorCodes.SECRETS_UNSUPPORTED, SandboxErrorCodes.SECRETS_REFUSED,
            SandboxErrorCodes.SECRETS_NEED_EGRESS_FILTERING, SandboxErrorCodes.SECRETS_FAILED,
            SandboxErrorCodes.SECRETS_OUTCOME_UNKNOWN,
            // SSH and the terminals through the platform: two of them are 502s
            SandboxErrorCodes.SSH_KEYS_BUSY, SandboxErrorCodes.SSH_UNAVAILABLE, SandboxErrorCodes.SSH_UNSUPPORTED,
            SandboxErrorCodes.SSH_KEYS_REVOKED, SandboxErrorCodes.SSH_KEY_REFUSED, SandboxErrorCodes.SSH_FAILED,
            SandboxErrorCodes.SSH_OUTCOME_UNKNOWN, SandboxErrorCodes.DENIED_BY_SANDBOX_RULES,
            SandboxErrorCodes.TERMINAL_UNAVAILABLE, SandboxErrorCodes.SESSIONS_NOT_CLOSABLE,
            // a sandbox with no end and the account's free sandbox (1 Dec 2026): no_end_unavailable is a 503, which
            // without it here would be read again as a lost answer until the wait's end
            SandboxErrorCodes.NO_END_NEEDS_CARD, SandboxErrorCodes.NO_END_UNAVAILABLE,
            SandboxErrorCodes.FREE_SANDBOX_OPTIONS, SandboxErrorCodes.FREE_SANDBOX_MCP_ONLY,
            SandboxErrorCodes.FREE_SANDBOX_EXISTS, SandboxErrorCodes.FREE_SANDBOX_CREATING,
            SandboxErrorCodes.FREE_SANDBOX_HOURS_USED, SandboxErrorCodes.FREE_SANDBOX_SIZE,
            SandboxErrorCodes.FREE_SANDBOX_UNAVAILABLE);

    /** The codes of a command's run that say it ran nothing and stay its key's answer. */
    private static final Set<String> RAN_NOTHING_KEY_BOUND = Set.of("exec_not_started", "sandbox_busy");
    /** Codes that only a command's own run answers with, never the route before it. */
    private static final Set<String> RUN_OUTCOME_RAN_NOTHING = Set.of("exec_not_started", "sandbox_busy",
            "sandbox_not_running");

    private static final Pattern MODE = Pattern.compile("^[0-7]{3,4}$");
    private static final Pattern CONTENT_RANGE = Pattern.compile("(?i)^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$");

    private final Transport t;

    Sandboxes(Transport t) {
        this.t = t;
    }

    // ---------------------------------------------------------------------------------------------------------
    // helpers

    /** One path segment, escaped. */
    static String seg(String v, String what) {
        if (v == null || v.isEmpty()) {
            throw new IllegalArgumentException("redu: " + what + " must be a non-empty string");
        }
        return escape(v);
    }

    /** Percent-encodes every byte but the unreserved characters of RFC 3986. */
    static String escape(String v) {
        StringBuilder sb = new StringBuilder();
        for (byte b : v.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.'
                    || c == '_' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return sb.toString();
    }

    /** No HTTP answer at all, or a 5xx whose body was not redu's own answer. */
    static boolean isNoAnswer(ReduException e) {
        if (e.is(ReduException.CANCELED)) {
            return false;
        }
        if (e.status() == 0) {
            return true;
        }
        return e.status() >= 500 && !SANDBOX_ANSWER_CODES.contains(e.code());
    }

    /**
     * A read refused 429 sandbox_busy: too many of the account's commands are running or being waited on at once (a
     * read with wait_ms counts as one), and redu's hint is to retry in a moment. A read changes nothing, so it is
     * read again, as an answer that never came is.
     */
    static boolean isBusyRead(ReduException e) {
        return e.status() == 429 && e.is("sandbox_busy");
    }

    /**
     * A read of a log refused 429 too_many_log_reads: at most 2 reads of the account's logs run at once. A read
     * changes nothing, so it is read again after its Retry-After.
     */
    static boolean isBusyLogRead(ReduException e) {
        return e.status() == 429 && e.is(SandboxErrorCodes.TOO_MANY_LOG_READS);
    }

    /**
     * The 202 of redu's: no answer within its wait. A sandbox carries an id and a command's result an exit code, so
     * neither is mistaken for one.
     */
    static PendingRequest pendingOf(Answer a) {
        if (a.status() != 202) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || m.has("id") || m.has("exit_code")) {
            return null;
        }
        PendingRequest p = Json.decode(m, PendingRequest.class);
        if (p == null || !"pending".equals(p.status()) || p.workflowId() == null || p.workflowId().isEmpty()) {
            return null;
        }
        return p;
    }

    static String newKey() {
        return "sdk-" + UUID.randomUUID();
    }

    private static Map<String, String> keyHeader(String key) {
        return key == null || key.isEmpty() ? null : Map.of("Idempotency-Key", key);
    }

    private static Sandbox decodeSandbox(Answer a, int status) {
        if (a.status() != status) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id")) {
            return null;
        }
        return Json.decode(m, Sandbox.class);
    }

    private static SandboxSnapshot decodeSnapshot(Answer a, int status) {
        if (a.status() != status) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id") || !Json.hasString(m, "status")) {
            return null;
        }
        return Json.decode(m, SandboxSnapshot.class);
    }

    private static PublicName decodeName(Answer a, int status) {
        if (a.status() != status) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "domain")) {
            return null;
        }
        return Json.decode(m, PublicName.class);
    }

    /** The web terminal: a url, and no kind or the kind "web" (an answer from before the field leaves it out). */
    private static Terminal decodeTerminal(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "url")) {
            return null;
        }
        String kind = Json.string(m, "kind");
        if (m.has("kind") && !OpenedTerminal.KIND_WEB.equals(kind)) {
            return null;
        }
        return Json.decode(m, Terminal.class);
    }

    /** A session through the platform's websocket: the kind "websocket", its url and its one-time token. */
    private static <T> T decodeSession(Answer a, Class<T> type) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !OpenedTerminal.KIND_WEBSOCKET.equals(Json.string(m, "kind")) || !Json.hasString(m, "url")
                || !Json.hasString(m, "token")) {
            return null;
        }
        return Json.decode(m, type);
    }

    /** A sandbox's lifecycle: its id, and idle_pause_changeable, as every lifecycle answer has them. */
    private static SandboxLifecycle decodeLifecycle(JsonNode m) {
        if (m == null || !m.isObject() || !Json.hasString(m, "id") || !m.path("idle_pause_changeable").isBoolean()) {
            return null;
        }
        return Json.decode(m, SandboxLifecycle.class);
    }

    private static LifecycleChanged decodeLifecycleChanged(Answer a) {
        ObjectNode m = Json.object(a.body());
        SandboxLifecycle l = decodeLifecycle(m);
        if (l == null) {
            return null;
        }
        LifecycleChanges changed = m.path("changed").isObject()
                ? Json.decode(m.get("changed"), LifecycleChanges.class)
                : new LifecycleChanges(null, null, null);
        if (changed == null) {
            return null;
        }
        return new LifecycleChanged(l, changed, m.path("as_recorded").asBoolean(false));
    }

    private static SandboxSecrets decodeSecrets(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id") || !m.path("secrets").isArray()) {
            return null;
        }
        return Json.decode(m, SandboxSecrets.class);
    }

    private static SandboxSsh decodeSsh(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id") || !m.path("keys").isArray()) {
            return null;
        }
        return Json.decode(m, SandboxSsh.class);
    }

    private static TemplateBuild decodeBuild(JsonNode m) {
        if (m == null || !m.isObject() || !Json.hasString(m, "id") || !Json.hasString(m, "image")
                || !Json.hasString(m, "status")) {
            return null;
        }
        return Json.decode(m, TemplateBuild.class);
    }

    private static TerminalClosed decodeTerminalClosed(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "terminal")) {
            return null;
        }
        return Json.decode(m, TerminalClosed.class);
    }

    private static ExtendedSandbox decodeExtended(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id")) {
            return null;
        }
        Sandbox sb = Json.decode(m, Sandbox.class);
        if (sb == null) {
            return null;
        }
        return new ExtendedSandbox(sb, Json.string(m, "previous_expires_at"), m.path("capped").asBoolean(false),
                m.path("extended").asBoolean(false));
    }

    private static ResizedSandbox decodeResized(Answer a) {
        if (a.status() != 200) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id")) {
            return null;
        }
        Sandbox sb = Json.decode(m, Sandbox.class);
        JsonNode r = m.path("resize");
        if (sb == null || !r.isObject()) {
            return null;
        }
        SandboxSize from = Json.decode(r.get("from"), SandboxSize.class);
        SandboxSize to = Json.decode(r.get("to"), SandboxSize.class);
        if (from == null || to == null) {
            return null;
        }
        return new ResizedSandbox(sb, from, to, Json.decode(m.get("price"), SandboxPrice.class));
    }

    private static EgressChange decodeEgressChange(Answer a) {
        if (a.status() != 200) {
            return null;
        }
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "id") || !m.path("egress").isObject()) {
            return null;
        }
        return Json.decode(m, EgressChange.class);
    }

    private static SandboxState decodeState(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null || !Json.hasString(m, "action") || !Json.hasString(m, "status")) {
            return null;
        }
        return Json.decode(m, SandboxState.class);
    }

    private static Command decodeCommandField(JsonNode n) {
        if (n == null || !n.isObject() || !Json.hasString(n, "id") || !Json.hasString(n, "status")) {
            return null;
        }
        return Json.decode(n, Command.class);
    }

    /** {command: {...}} from an answer. */
    private static Command commandOf(Answer a) {
        ObjectNode m = Json.object(a.body());
        if (m == null) {
            return null;
        }
        return decodeCommandField(m.get("command"));
    }

    private static ReduException endedWithout(int status, String workflowId, String message) {
        return ReduException.builder(status, ReduException.UNEXPECTED_ANSWER, message).request("GET", "")
                .workflowId(workflowId).build();
    }

    /**
     * A GET of templates, the list or one sandbox, or of a background command. Its 202 has a workflow id that GET
     * /v1/sandboxes/requests does not read, and says "Ask again in a moment", so a 202 is asked again, and so is an
     * answer that never came (a read changes nothing) or a busy one, or a read of a log refused for the account's
     * other reads of logs (after its Retry-After), up to three times in all.
     */
    private Answer read(String path, String what) {
        final int attempts = 3;
        ReduException last = null;
        for (int i = 0; i < attempts; i++) {
            if (i > 0) {
                Duration wait = t.pollInterval;
                if (last != null && isBusyLogRead(last) && last.retryAfter().isPresent()) {
                    Duration ra = last.retryAfter().get();
                    if (ra.compareTo(Transport.MAX_RETRY_AFTER) > 0) {
                        throw last;
                    }
                    if (ra.compareTo(wait) > 0) {
                        wait = ra;
                    }
                }
                Transport.sleep(wait, "GET", path);
            }
            Answer a;
            try {
                a = t.request("GET", path, null, null);
            } catch (ReduException e) {
                if (isNoAnswer(e) || isBusyRead(e) || isBusyLogRead(e)) {
                    last = e;
                    continue;
                }
                throw e;
            }
            PendingRequest p = pendingOf(a);
            if (p != null) {
                last = ReduException.builder(202, ReduException.STILL_PENDING,
                        "redu had no answer for " + what + " after " + attempts + " tries.")
                        .hint("The sandbox service is slow right now. Try again in a minute.")
                        .request("GET", path).workflowId(p.workflowId()).build();
                continue;
            }
            return a;
        }
        throw last;
    }

    // ---------------------------------------------------------------------------------------------------------
    // reads

    /** Reads GET /v1/sandboxes/templates: the templates a sandbox can be made from, each with its size and price. */
    public List<Template> templates() {
        String path = "/v1/sandboxes/templates";
        Answer a = read(path, "the templates");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("templates").isArray()) {
            List<Template> out = new ArrayList<>();
            for (JsonNode n : m.get("templates")) {
                Template x = Json.decode(n, Template.class);
                if (x == null) {
                    throw Transport.unexpected(a, "GET", path, "the templates");
                }
                out.add(x);
            }
            return out;
        }
        throw Transport.unexpected(a, "GET", path, "the templates");
    }

    /** Reads GET /v1/sandboxes: the caller's live sandboxes. */
    public List<Sandbox> list() {
        String path = "/v1/sandboxes";
        Answer a = read(path, "the list of sandboxes");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("sandboxes").isArray()) {
            List<Sandbox> out = new ArrayList<>();
            for (JsonNode n : m.get("sandboxes")) {
                Sandbox x = Json.decode(n, Sandbox.class);
                if (x == null) {
                    throw Transport.unexpected(a, "GET", path, "the list");
                }
                out.add(x);
            }
            return out;
        }
        throw Transport.unexpected(a, "GET", path, "the list");
    }

    /** Reads GET /v1/sandboxes/{id}: one sandbox. 404 sandbox_not_found once it is deleted or has ended. */
    public Sandbox get(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id");
        Answer a = read(path, "the sandbox");
        Sandbox sb = decodeSandbox(a, 200);
        if (sb == null) {
            throw Transport.unexpected(a, "GET", path, "the sandbox");
        }
        return sb;
    }

    // ---------------------------------------------------------------------------------------------------------
    // create and delete

    /** {@link #create(CreateSandboxInput, CreateOptions)} with the defaults. */
    public Sandbox create(CreateSandboxInput in) {
        return create(in, null);
    }

    /**
     * Sends POST /v1/sandboxes and returns the sandbox once it is running (201). When redu answers 202 (still being
     * made after about 40 s), the request is waited on through GET /v1/sandboxes/requests/{workflow_id}.
     * {@link #startCreate} does not wait.
     *
     * <p>Its lifetime ({@link CreateSandboxInput#timeoutS}) is seconds up to the account's longest life
     * ({@link SandboxLimits#maxLifetimeS()}), or {@link #NO_END} for a sandbox with no end where
     * {@link SandboxLimits#noEnd()} is true (403 no_end_needs_card for an account with no card; 403
     * free_sandbox_options for the free sandbox, which never has no end; 503 no_end_unavailable when it cannot be given
     * now). {@link CreateSandboxInput#free} asks for the account's free sandbox, or a paid one.
     *
     * <p>A create whose answer was lost is never sent again by this client: it may still be running, and a second
     * one makes a second sandbox ({@link #list} shows the first once it is ready). See
     * {@link CreateOptions#idempotencyKey}.
     */
    public Sandbox create(CreateSandboxInput in, CreateOptions opts) {
        Started<Sandbox> s = startCreate(in, opts);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), opts == null ? null : opts.waitTimeout);
        if (st.sandbox() == null) {
            throw endedWithout(201, s.pending().workflowId(), "redu ended the create without a sandbox.");
        }
        return st.sandbox();
    }

    /**
     * Sends POST /v1/sandboxes and does not wait: the running sandbox (201), or the 202's {@link PendingRequest},
     * whose workflowId is read with {@link #getRequest} or {@link #waitForRequest}.
     */
    public Started<Sandbox> startCreate(CreateSandboxInput in, CreateOptions opts) {
        if (in == null || (in.template() != null ? in.template().isEmpty() : in.snapshot().isEmpty())) {
            throw new IllegalArgumentException("redu: create needs a template (CreateSandboxInput.of) or a snapshot "
                    + "(CreateSandboxInput.fromSnapshot)");
        }
        String path = "/v1/sandboxes";
        Answer a = t.request("POST", path, in.toJson(), keyHeader(opts == null ? null : opts.idempotencyKey));
        Sandbox sb = decodeSandbox(a, 201);
        if (sb != null) {
            return Started.done(sb);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the create");
    }

    /** {@link #delete(String, WaitOptions)} with the defaults. */
    public void delete(String id) {
        delete(id, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id} and returns once the sandbox is gone (204). A 202 is waited on through GET
     * /v1/sandboxes/requests/{workflow_id}. {@link #startDelete} does not wait.
     */
    public void delete(String id, WaitOptions opts) {
        Started<Void> s = startDelete(id);
        if (!s.isDone()) {
            waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        }
    }

    /** Sends DELETE /v1/sandboxes/{id} and does not wait: done once the sandbox is gone (204), or the 202's request. */
    public Started<Void> startDelete(String id) {
        // No body: the API refuses any field.
        return noContent("DELETE", "/v1/sandboxes/" + seg(id, "id"), "the delete");
    }

    /** A request answered 204 when done, or 202 while it runs. */
    private Started<Void> noContent(String method, String path, String what) {
        Answer a = t.request(method, path, null, null);
        if (a.status() == 204) {
            return Started.done(null);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, method, path, what);
    }

    // ---------------------------------------------------------------------------------------------------------
    // exec and the keyed loop

    /** {@link #exec(String, ExecInput, ExecOptions)} with the defaults. */
    public ExecOutcome exec(String id, ExecInput in) {
        return exec(id, in, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/exec: one command, answered with its exit code and output once it has ended (at
     * most 30 s: start longer work in the background with {@link #startCommand}).
     *
     * <p>A command is not safe to run twice, so every call carries an Idempotency-Key (yours, or a new random one),
     * and the answers decide what happens next:
     *
     * <ul>
     *   <li>202 (no result after about 40 s), a lost connection, a proxy's error page, or a 2xx whose body is not
     *       JSON: sent again with the SAME key, which never runs the command twice and answers from its first run;
     *   <li>502 exec_outcome_unknown: sent once more with the same key; a second one is how the run ended
     *       ({@link Ran#UNKNOWN});
     *   <li>502 exec_result_lost: thrown, {@link Ran#YES}: check its effects before running it again;
     *   <li>503 exec_not_started and 429 sandbox_busy: nothing ran, and the key keeps that answer for about a day, so
     *       the client tries once more under a NEW key when the key is its own, and otherwise throws ({@link Ran#NO});
     *   <li>409 idempotency_key_reused, and any other refusal: thrown, {@link Ran#NO}, or {@link Ran#UNKNOWN} when
     *       an earlier request of this call may have started it.
     * </ul>
     *
     * <p>Every {@link ReduException} of exec has {@link ReduException#ran()} and
     * {@link ReduException#idempotencyKey()} set. To repeat a command yourself after {@link Ran#UNKNOWN}, call exec
     * again with the same input and that key.
     */
    public ExecOutcome exec(String id, ExecInput in, ExecOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/exec";
        if (in == null) {
            throw new IllegalArgumentException("redu: exec needs a command: ExecInput.argv or ExecInput.command");
        }
        Keyed<ExecResult> k = keyed(path, in.toJson(), opts, "exec", "the command", a -> {
            if (a.status() != 200) {
                return null;
            }
            ObjectNode m = Json.object(a.body());
            if (m == null || !m.has("exit_code")) {
                return null;
            }
            return Json.decode(m, ExecResult.class);
        });
        return new ExecOutcome(k.value, k.key, k.attempts);
    }

    private record Keyed<T>(T value, String key, int attempts) {
    }

    /**
     * The loop every command start follows (exec, startCommand): each request carries an Idempotency-Key, and the
     * answers' own rules decide what happens next (see {@link #exec}). accept reads a successful answer, or returns
     * null when it was not one.
     */
    private <T> Keyed<T> keyed(String path, ObjectNode body, ExecOptions opts, String method, String what,
            Function<Answer, T> accept) {
        boolean ownKey = opts != null && opts.idempotencyKey != null && !opts.idempotencyKey.isEmpty();
        String key = ownKey ? opts.idempotencyKey : newKey();
        int maxAttempts = opts == null || opts.maxAttempts <= 0 ? ExecOptions.DEFAULT_ATTEMPTS : opts.maxAttempts;
        Duration poll = t.pollInterval;
        // An earlier request under this key may have started the command (its answer was lost, or was a 202).
        boolean mayHaveStarted = false;
        boolean outcomeUnknownSeen = false;
        boolean renewed = false;
        ReduException last = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Answer a;
            try {
                a = t.request("POST", path, body, Map.of("Idempotency-Key", key));
            } catch (ReduException e) {
                if (e.is(ReduException.CANCELED)) {
                    // a request in flight may have reached redu
                    throw e.withRan(Ran.UNKNOWN, key);
                }
                // A 2xx whose body is not JSON got through, so the command may have run: the same as a lost answer,
                // never Ran.NO.
                boolean gotThrough = e.status() >= 200 && e.status() < 300;
                if (isNoAnswer(e) || gotThrough) {
                    mayHaveStarted = true;
                    last = e.withRan(Ran.UNKNOWN, key);
                    if (attempt < maxAttempts) {
                        waitBetween(poll, path, Ran.UNKNOWN, key);
                    }
                    continue;
                }
                if (e.is("exec_outcome_unknown")) {
                    // A run can end this way, and the route can also lose sight of a run that goes on: one repeat
                    // with the key tells the two apart.
                    last = e.withRan(Ran.UNKNOWN, key);
                    if (outcomeUnknownSeen) {
                        throw last;
                    }
                    outcomeUnknownSeen = true;
                    mayHaveStarted = true;
                    continue;
                }
                if (e.is("exec_result_lost")) {
                    throw e.withRan(Ran.YES, key);
                }
                if (RAN_NOTHING_KEY_BOUND.contains(e.code())) {
                    // The key's own run ran nothing, and keeps this answer about a day.
                    if (!ownKey && !renewed && attempt < maxAttempts) {
                        last = e.withRan(Ran.NO, key);
                        renewed = true;
                        key = newKey();
                        mayHaveStarted = false;
                        outcomeUnknownSeen = false;
                        waitBetween(poll, path, Ran.NO, key);
                        continue;
                    }
                    throw e.withRan(Ran.NO, key);
                }
                // A refusal. After a request whose answer was lost, only a run's own outcome says nothing ran; a
                // refusal from before the run (404 once the sandbox is deleted, a gate) says nothing about that run.
                if (mayHaveStarted && !RUN_OUTCOME_RAN_NOTHING.contains(e.code())) {
                    throw e.withRan(Ran.UNKNOWN, key);
                }
                throw e.withRan(Ran.NO, key);
            }
            T v = accept.apply(a);
            if (v != null) {
                return new Keyed<>(v, key, attempt);
            }
            PendingRequest p = pendingOf(a);
            if (p != null) {
                // Sent within 30 s of its request or never, and one already sent may still start later: asking
                // again with the key answers from that run once it has a result.
                mayHaveStarted = true;
                last = ReduException.builder(202, ReduException.STILL_PENDING, p.message())
                        .hint("Call " + method + " again with exactly the same command and idempotencyKey \"" + key
                                + "\": that never runs it twice. Check its effects before running it under a new key.")
                        .request("POST", path).workflowId(p.workflowId()).ran(Ran.UNKNOWN).idempotencyKey(key)
                        .build();
                continue;
            }
            throw Transport.unexpected(a, "POST", path, what).withRan(Ran.UNKNOWN, key);
        }
        throw last;
    }

    /** Waits between attempts; an interruption ends the call with CANCELED and this Ran. */
    private static void waitBetween(Duration d, String path, Ran ran, String key) {
        try {
            Transport.sleep(d, "POST", path);
        } catch (ReduException e) {
            throw e.withRan(ran, key);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // public names

    /** {@link #addPublicName(String, PublicNameInput, CreateOptions)} with the defaults. */
    public PublicName addPublicName(String id, PublicNameInput in) {
        return addPublicName(id, in, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/dns: a public https name for one port of a sandbox made with isPublic (201 with
     * its id, domain, port and url, once it serves). The program must listen on 0.0.0.0:&lt;port&gt;. A 202 is waited
     * on. 409 sandbox_not_public for a sandbox made without isPublic, 409 port_already_named for a port that has one
     * or is getting one.
     */
    public PublicName addPublicName(String id, PublicNameInput in, CreateOptions opts) {
        Started<PublicName> s = startAddPublicName(id, in, opts);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), opts == null ? null : opts.waitTimeout);
        if (st.name() == null) {
            throw endedWithout(201, s.pending().workflowId(), "redu ended the public name's add without a name.");
        }
        return st.name();
    }

    /** Sends POST /v1/sandboxes/{id}/dns and does not wait: the name (201), or the 202's request. */
    public Started<PublicName> startAddPublicName(String id, PublicNameInput in, CreateOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/dns";
        if (in == null) {
            throw new IllegalArgumentException("redu: addPublicName needs a port");
        }
        Answer a = t.request("POST", path, in.toJson(), keyHeader(opts == null ? null : opts.idempotencyKey));
        PublicName n = decodeName(a, 201);
        if (n != null) {
            return Started.done(n);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the public name");
    }

    /** {@link #removePublicName(String, String, WaitOptions)} with the defaults. */
    public void removePublicName(String id, String dnsId) {
        removePublicName(id, dnsId, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/dns/{dns_id} (dnsId is a {@link PublicName#id()}) and returns once the name no
     * longer serves. A 202 is waited on. It also works on a deleted sandbox that kept a name.
     */
    public void removePublicName(String id, String dnsId, WaitOptions opts) {
        Started<Void> s = startRemovePublicName(id, dnsId);
        if (!s.isDone()) {
            waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        }
    }

    /** Sends DELETE /v1/sandboxes/{id}/dns/{dns_id} and does not wait: done (204), or the 202's request. */
    public Started<Void> startRemovePublicName(String id, String dnsId) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/dns/" + seg(dnsId, "dnsId");
        return noContent("DELETE", path, "the removal");
    }

    // ---------------------------------------------------------------------------------------------------------
    // requests that answered 202

    /**
     * Reads GET /v1/sandboxes/requests/{workflow_id} once: still running (done false), or how it ended. A request
     * that ended in a failure is thrown as the {@link ReduException} it ended with (redu answers it as the request
     * itself would have been answered), with its workflowId set. Only the caller's own requests are found.
     */
    public RequestState getRequest(String workflowId) {
        String path = "/v1/sandboxes/requests/" + seg(workflowId, "workflowId");
        RequestKind kind = RequestKind.of(workflowId);
        Answer a;
        try {
            a = t.request("GET", path, null, null);
        } catch (ReduException e) {
            throw e.withWorkflowId(workflowId);
        }
        PendingRequest pd = pendingOf(a);
        if (pd != null) {
            return RequestState.running(kind, workflowId, pd.message());
        }
        Object v = null;
        int s = a.status();
        if (kind == RequestKind.CREATE || kind == RequestKind.FORK) {
            v = decodeSandbox(a, 201);
        } else if (kind == RequestKind.ADD_PUBLIC_NAME) {
            v = decodeName(a, 201);
        } else if (kind == RequestKind.TAKE_SNAPSHOT) {
            v = decodeSnapshot(a, 201);
        } else if ((kind == RequestKind.DELETE || kind == RequestKind.REMOVE_PUBLIC_NAME
                || kind == RequestKind.DELETE_SNAPSHOT || kind == RequestKind.DELETE_TEMPLATE) && s == 204) {
            return RequestState.ended(kind, workflowId, null);
        } else if (kind == RequestKind.TERMINAL && s == 201) {
            v = decodeTerminal(a);
        } else if (kind == RequestKind.TERMINAL && s == 200) {
            v = decodeTerminalClosed(a);
        } else if (kind == RequestKind.EXTEND && s == 200) {
            v = decodeExtended(a);
        } else if (kind == RequestKind.STATE_CHANGE && s == 200) {
            v = decodeState(a);
        } else if (kind == RequestKind.RESIZE) {
            v = decodeResized(a);
        } else if (kind == RequestKind.CHANGE_EGRESS) {
            v = decodeEgressChange(a);
        } else if (kind == RequestKind.LIFECYCLE && s == 200) {
            // a lifecycle change, a change of secrets and a change of SSH keys answer 200 as the change itself does; a
            // template build's start 201 with the build; a template's delete 204 (above)
            v = decodeLifecycleChanged(a);
        } else if (kind == RequestKind.SECRETS && s == 200) {
            v = decodeSecrets(a);
        } else if (kind == RequestKind.SSH_KEYS && s == 200) {
            v = decodeSsh(a);
        } else if (kind == RequestKind.TEMPLATE_BUILD && s == 201) {
            v = decodeBuild(Json.object(a.body()));
        }
        if (v != null) {
            return RequestState.ended(kind, workflowId, v);
        }
        if (kind == RequestKind.TERMINAL) {
            // A terminal's answers may carry its password: never copied into an error's details.
            throw Transport.noSecret(a, "GET", path, "the request").withWorkflowId(workflowId);
        }
        throw Transport.unexpected(a, "GET", path, "the request").withWorkflowId(workflowId);
    }

    /**
     * Reads {@link #getRequest} until the request has ended, every poll interval, for at most timeout (null or zero:
     * the longest the request can run, {@link RequestKind#limit()}). A read that got no answer of redu's (a lost
     * connection, a proxy's page, a rate limit) is read again within the wait. redu's own 500 sandbox_request_failed
     * cannot say whether the read failed or the request did, so it is read once more, and a second one is the
     * request's outcome. Any other error is how the request ended, or a refusal of the read (404
     * sandbox_request_not_found: not the caller's, or no longer kept), and is thrown.
     *
     * @throws ReduException {@link ReduException#WAIT_TIMEOUT} with the workflowId when it is still running at the
     *     end of the wait
     */
    public RequestState waitForRequest(String workflowId, Duration timeout) {
        RequestKind kind = RequestKind.of(workflowId);
        Duration limit = timeout;
        if (limit == null || limit.isZero() || limit.isNegative()) {
            limit = kind != null ? kind.limit() : RequestKind.CREATE.limit();
        }
        long deadline = System.nanoTime() + limit.toNanos();
        Duration poll = t.pollInterval;
        String path = "/v1/sandboxes/requests/" + seg(workflowId, "workflowId");
        boolean failedOnce = false;
        ReduException last = null;
        while (true) {
            long readStarted = System.nanoTime();
            try {
                RequestState st = getRequest(workflowId);
                failedOnce = false;
                last = null;
                if (st.done()) {
                    return st;
                }
            } catch (ReduException e) {
                if (e.is(ReduException.CANCELED)) {
                    throw e;
                } else if (e.is("rate_limited") || isNoAnswer(e)) {
                    last = e;
                } else if (e.is("sandbox_request_failed") && !failedOnce) {
                    failedOnce = true;
                    last = e;
                } else {
                    throw e;
                }
            }
            // redu holds a read of a request still running up to about 10 s, answering as soon as it ends: after a held
            // read the next one is sent at once, and only a quick answer waits out the rest of the poll interval.
            Duration rest = poll.minusNanos(System.nanoTime() - readStarted);
            if (rest.isNegative()) {
                rest = Duration.ZERO;
            }
            if (System.nanoTime() + rest.toNanos() - deadline > 0) {
                String hint = "Read it later with getRequest or waitForRequest.";
                if (kind == RequestKind.CREATE) {
                    hint += " Do not create another sandbox meanwhile, or there will be two.";
                } else if (kind == RequestKind.FORK) {
                    hint += " Do not fork the sandbox again meanwhile, or there will be two copies.";
                } else if (kind == RequestKind.TAKE_SNAPSHOT) {
                    hint += " The snapshot may still be taken: list the snapshots before taking another.";
                } else if (kind == RequestKind.LIFECYCLE) {
                    hint += " Do not change its lifecycle again meanwhile (409 lifecycle_busy): getLifecycle shows it"
                            + " once it is changed.";
                } else if (kind == RequestKind.SECRETS) {
                    hint += " Do not change its secrets again meanwhile (409 secrets_change_busy): get lists them"
                            + " (names and hosts) once they are changed.";
                } else if (kind == RequestKind.SSH_KEYS) {
                    hint += " Do not change its SSH keys again meanwhile (409 ssh_keys_busy): getSsh shows its keys"
                            + " once they are changed.";
                } else if (kind == RequestKind.TEMPLATE_BUILD) {
                    hint += " Do not build it again meanwhile: listTemplateBuilds lists it once it is accepted.";
                }
                throw ReduException.builder(last != null ? last.status() : 202, ReduException.WAIT_TIMEOUT,
                        "The request was still running after " + Transport.human(limit) + " of waiting.")
                        .hint(hint).request("GET", path).workflowId(workflowId).cause(last).build();
            }
            try {
                Transport.sleep(rest, "GET", path);
            } catch (ReduException e) {
                throw e.withWorkflowId(workflowId);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // terminal

    /** {@link #openTerminal(String, TerminalInput, WaitOptions)} with the defaults. */
    public OpenedTerminal openTerminal(String id) {
        return openTerminal(id, null, null);
    }

    /** {@link #openTerminal(String, TerminalInput, WaitOptions)} with redu's terminal size and idle timeout. */
    public OpenedTerminal openTerminal(String id, WaitOptions opts) {
        return openTerminal(id, null, opts);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/terminal: a root shell in the sandbox. in (null for redu's defaults) sets the
     * size and the idle timeout of a terminal over the platform's websocket; the web terminal ignores them.
     *
     * <p>Where the platform offers terminals over its websocket, any live sandbox gets one, private ones included: a
     * {@link TerminalSession} with a url and a one-time token, good for 60 seconds and one session; connect with a
     * websocket client of your own. When redu answers 202 (a suspended sandbox is woken first), it keeps no token for
     * later and says to open it again, so the client does, after the poll interval, up to
     * {@link #SESSION_OPEN_ATTEMPTS} requests in all, then throws {@link ReduException#STILL_PENDING} (status 202, with
     * the last request's workflowId). 409 sandbox_not_running.
     *
     * <p>Elsewhere, a sandbox made with isPublic gets the web terminal: a {@link Terminal} with its url, username and
     * password once it serves (201). When redu answers 202, the request is waited on and the password from the 202 is
     * kept in the Terminal returned. Opened again, the web terminal restarts with a new password and keeps its url. 409
     * sandbox_not_public for a sandbox made without isPublic, 409 terminal_busy while its terminal is being opened or
     * closed. If the wait fails ({@link ReduException#WAIT_TIMEOUT}), the password the 202 carried is lost with it, and
     * the terminal may still open with it: use {@link #startOpenTerminal} to keep the password across a long wait, or
     * open it again.
     *
     * <p>No error of this client ever carries a token or a password.
     */
    public OpenedTerminal openTerminal(String id, TerminalInput in, WaitOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/terminal";
        String workflowId = null;
        for (int attempt = 1; attempt <= SESSION_OPEN_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                sleepBefore(path, workflowId);
            }
            Started<OpenedTerminal> s = startOpenTerminal(id, in);
            if (s.isDone()) {
                return s.value();
            }
            PendingRequest p = s.pending();
            if (OpenedTerminal.KIND_WEB.equals(p.kind()) || p.password() != null) {
                // the web terminal: its password now, its url at the request's end
                RequestState st = waitForRequest(p.workflowId(), WaitOptions.of(opts));
                if (st.terminal() == null) {
                    throw endedWithout(200, p.workflowId(), "redu ended the terminal's open without a terminal.");
                }
                return st.terminal().withLogin(p.password(), p.username(), p.note());
            }
            // a terminal over the websocket that was not ready within redu's wait: its token is not kept, open it again
            workflowId = p.workflowId();
        }
        throw sessionStillPending(path, workflowId, "terminal");
    }

    /** {@link #startOpenTerminal(String, TerminalInput)} with redu's terminal size and idle timeout. */
    public Started<OpenedTerminal> startOpenTerminal(String id) {
        return startOpenTerminal(id, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/terminal once and does not wait: the terminal (201), or the 202's
     * {@link PendingRequest}. A web terminal's 202 carries the username and the password (answered only there), while
     * the url is read with {@link #getRequest} or {@link #waitForRequest}. A websocket terminal's 202 carries neither:
     * its workflowId is not read at /v1/sandboxes/requests, and the terminal is opened again instead.
     *
     * <p>A lost answer is never sent again by this client: a second open makes a new password or token, which only
     * that second answer carries.
     */
    public Started<OpenedTerminal> startOpenTerminal(String id, TerminalInput in) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/terminal";
        // strict, and no body is fine (the web terminal takes none of its fields). No
        // Idempotency-Key: redu never stores this route's answer.
        Answer a = t.request("POST", path, in == null ? null : in.toJson(), null);
        if (a.status() == 201) {
            TerminalSession session = decodeSession(a, TerminalSession.class);
            if (session != null) {
                return Started.done(session);
            }
            Terminal term = decodeTerminal(a);
            if (term != null) {
                return Started.done(term);
            }
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        // Never Transport.unexpected: this route's 201 and 202 carry a password or a token.
        throw Transport.noSecret(a, "POST", path, "the terminal's open");
    }

    /** Waits the poll interval before a session is asked for again; an interruption keeps the last workflowId. */
    private void sleepBefore(String path, String workflowId) {
        try {
            Transport.sleep(t.pollInterval, "POST", path);
        } catch (ReduException e) {
            throw workflowId == null ? e : e.withWorkflowId(workflowId);
        }
    }

    /** A session through the platform that was still not ready after {@link #SESSION_OPEN_ATTEMPTS} requests. */
    private static ReduException sessionStillPending(String path, String workflowId, String what) {
        return ReduException.builder(202, ReduException.STILL_PENDING,
                "redu had no " + what + " ready after " + SESSION_OPEN_ATTEMPTS + " tries.")
                .hint("A suspended sandbox is woken first, which can take a minute or two: open it again in a moment.")
                .request("POST", path).workflowId(workflowId).build();
    }

    /** {@link #closeTerminal(String, WaitOptions)} with the defaults. */
    public TerminalClosed closeTerminal(String id) {
        return closeTerminal(id, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/terminal: the web terminal stopped and its public name removed, answered with
     * what the stop found ({@link TerminalClosed#terminal()} is STOPPED, NONE or NOT_STOPPED). A 202 is waited on. A
     * sandbox with no terminal is closed all the same. It also ends the terminals opened over the platform's websocket
     * where it can ({@link TerminalClosed#platformTerminals()} is PLATFORM_ENDED or PLATFORM_NOT_CLOSED).
     */
    public TerminalClosed closeTerminal(String id, WaitOptions opts) {
        Started<TerminalClosed> s = startCloseTerminal(id);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.terminalClosed() == null) {
            throw endedWithout(201, s.pending().workflowId(),
                    "redu ended the terminal's close without saying what it found.");
        }
        return st.terminalClosed();
    }

    /** Sends DELETE /v1/sandboxes/{id}/terminal and does not wait: what the close found (200), or the 202's request. */
    public Started<TerminalClosed> startCloseTerminal(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/terminal";
        Answer a = t.request("DELETE", path, null, null);
        if (a.status() == 200) {
            TerminalClosed c = decodeTerminalClosed(a);
            if (c != null) {
                return Started.done(c);
            }
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "DELETE", path, "the terminal's close");
    }

    // ---------------------------------------------------------------------------------------------------------
    // extend, pause, suspend, resume

    /** {@link #extend(String, int, ExtendOptions)} with the defaults. */
    public ExtendedSandbox extend(String id, int timeoutS) {
        return extend(id, timeoutS, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/extend: the sandbox then lives timeoutS seconds from now (60 or more, up to the
     * account's longest life: {@link SandboxLimits#maxLifetimeS()}), never less than it already would, and, where a
     * longest life holds, never past it (capped says it cut the ask): the platform's (maxExpiresAt, null where it has
     * none), and 30 days after its create for an account with no card and for the free sandbox. It returns the sandbox
     * with its new expiresAt (null: no end), previousExpiresAt and extended (false when it already lived longer, or had
     * no end). A 202 is waited on; {@link #startExtend} does not wait.
     *
     * <p>timeoutS {@link #NO_END} (0) takes its end away: a sandbox with no end, only where
     * {@link SandboxLimits#noEnd()} is true (403 no_end_needs_card for an account with no card; 403 free_sandbox_options
     * for the free sandbox, which never has no end; 400 validation_error for a sandbox with volumes; 503
     * no_end_unavailable when no end cannot be given now, and it keeps the end it had). A sandbox with no end keeps it: a
     * later extend changes nothing. This client caps no lifetime: redu refuses one the account may not have (400
     * validation_error).
     *
     * <p>Safe to call again, so it works as a keep-alive: send no idempotencyKey then. It is not sent again by the
     * client on a lost answer: call it again. It keeps costing while it lives. 409 sandbox_deleting; 402
     * max_spend_reached or spend_cap_reached; 404 sandbox_not_found once it has ended.
     */
    public ExtendedSandbox extend(String id, int timeoutS, ExtendOptions opts) {
        Started<ExtendedSandbox> s = startExtend(id, timeoutS, opts);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), opts == null ? null : opts.waitTimeout);
        if (st.extended() == null) {
            throw endedWithout(200, s.pending().workflowId(), "redu ended the extend without the sandbox.");
        }
        return st.extended();
    }

    /** Sends POST /v1/sandboxes/{id}/extend and does not wait: the extended sandbox (200), or the 202's request. */
    public Started<ExtendedSandbox> startExtend(String id, int timeoutS, ExtendOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/extend";
        ObjectNode body = Json.MAPPER.createObjectNode().put("timeout_s", timeoutS);
        Answer a = t.request("POST", path, body, keyHeader(opts == null ? null : opts.idempotencyKey));
        if (a.status() == 200) {
            ExtendedSandbox x = decodeExtended(a);
            if (x != null) {
                return Started.done(x);
            }
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the extend");
    }

    /** {@link #pause(String, WaitOptions)} with the defaults. */
    public SandboxState pause(String id) {
        return pause(id, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/pause: its CPUs stop and it keeps its memory. While paused it runs no commands
     * (409 sandbox_not_running) and its public names do not answer; it is billed for its memory as while it runs,
     * never for CPU, and is still deleted at its expiresAt. already is true when it was paused. 409
     * sandbox_suspended (a suspended sandbox cannot be paused), 409 sandbox_state_busy while another pause, suspend
     * or resume of it runs. A 202 is waited on.
     *
     * <p>No Idempotency-Key is ever sent with a state change: redu keys its replay cache on the credential and the
     * key whatever the route, so a reused key would replay a pause's answer for a resume. A lost answer is not sent
     * again by the client: calling again is safe.
     */
    public SandboxState pause(String id, WaitOptions opts) {
        return changeState(id, "pause", opts);
    }

    /** {@link #resume(String, WaitOptions)} with the defaults. */
    public SandboxState resume(String id) {
        return resume(id, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/resume: a paused or suspended sandbox runs again as it was (from "disk" after a
     * suspend), billed for its memory again and for CPU while busy. already is true when it was running. 409
     * sandbox_resume_unavailable: no room right now, it stays suspended with its memory and files (try again in a
     * few minutes). Needs an account that can pay, as a create does (402 otherwise).
     */
    public SandboxState resume(String id, WaitOptions opts) {
        return changeState(id, "resume", opts);
    }

    /** {@link #suspend(String, WaitOptions)} with the defaults. */
    public SandboxState suspend(String id) {
        return suspend(id, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/suspend: its memory and disk are saved and its memory freed, so it is not billed
     * for memory while suspended. Its programs stop until a resume, or its next command (which resumes it first). It
     * still counts against the account's limits and is still deleted at its expiresAt. 409 sandbox_cannot_suspend
     * while a command or file transfer runs in it, or a moment after its create (try again in a minute, or pause it).
     */
    public SandboxState suspend(String id, WaitOptions opts) {
        return changeState(id, "suspend", opts);
    }

    /** Sends the pause and does not wait: the state (200), or the 202's request ("sandbox-state-&lt;id&gt;"). */
    public Started<SandboxState> startPause(String id) {
        return startState(id, "pause");
    }

    /** Sends the resume and does not wait. See {@link #startPause}. */
    public Started<SandboxState> startResume(String id) {
        return startState(id, "resume");
    }

    /** Sends the suspend and does not wait. See {@link #startPause}. */
    public Started<SandboxState> startSuspend(String id) {
        return startState(id, "suspend");
    }

    private SandboxState changeState(String id, String action, WaitOptions opts) {
        Started<SandboxState> s = startState(id, action);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.state() == null) {
            throw endedWithout(200, s.pending().workflowId(),
                    "redu ended the " + action + " without the sandbox's state.");
        }
        return st.state();
    }

    // ---------------------------------------------------------------------------------------------------------
    // resize

    /** {@link #resize(String, ResizeInput, WaitOptions)} with the defaults. */
    public ResizedSandbox resize(String id, ResizeInput in) {
        return resize(id, in, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/resize: a running sandbox's vCPUs (1 to 4) and memory (1024 to 8192 MB, within its
     * template's range) changed live; nothing restarts, and its files and programs stay. It returns the sandbox at its
     * new size, with its size before and after and its price at that size, which it is billed at from then on. A 202
     * is waited on through GET /v1/sandboxes/requests/sandbox-resize-&lt;id&gt;; {@link #startResize} does not wait.
     *
     * <p>The size is a target, not a step, so asking again for the same size is safe. 409 resize_not_available
     * ({@link SandboxErrorCodes#RESIZE_NOT_AVAILABLE}): its template cannot be resized, and nothing changed: create a
     * sandbox at the size you need. 400 resize_out_of_range; 409 resize_refused (try again in a minute), resize_busy
     * (another resize of it runs: the error's workflowId is that resize's), sandbox_not_running (resume it first),
     * quota_exceeded; 429 resize_limit_reached; 502 resize_failed (nothing changed), resize_incomplete and
     * resize_outcome_unknown ({@link #get} shows the size it has, which is what it is billed at). The free sandbox keeps
     * its size: 403 free_sandbox_size ({@link SandboxErrorCodes#FREE_SANDBOX_SIZE}).
     */
    public ResizedSandbox resize(String id, ResizeInput in, WaitOptions opts) {
        Started<ResizedSandbox> s = startResize(id, in);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.resized() == null) {
            throw endedWithout(200, s.pending().workflowId(), "redu ended the resize without the sandbox.");
        }
        return st.resized();
    }

    /** Sends POST /v1/sandboxes/{id}/resize and does not wait: the sandbox at its new size (200), or the 202's request. */
    public Started<ResizedSandbox> startResize(String id, ResizeInput in) {
        if (in == null) {
            throw new IllegalArgumentException("redu: a resize needs vcpus, memoryMb or both");
        }
        String path = "/v1/sandboxes/" + seg(id, "id") + "/resize";
        ObjectNode body = in.toJson();
        Answer a;
        try {
            a = t.request("POST", path, body, null);
        } catch (ReduException e) {
            // one resize at a time per sandbox, under one workflow id
            if (e.is(SandboxErrorCodes.RESIZE_BUSY)) {
                throw e.withWorkflowId("sandbox-resize-" + id);
            }
            throw e;
        }
        ResizedSandbox r = decodeResized(a);
        if (r != null) {
            return Started.done(r);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the resize");
    }

    // ---------------------------------------------------------------------------------------------------------
    // egress rules

    /** {@link #changeEgress(String, EgressPolicy, WaitOptions)} with the defaults. */
    public EgressChange changeEgress(String id, EgressPolicy egress) {
        return changeEgress(id, egress, null);
    }

    /**
     * Sends PUT /v1/sandboxes/{id}/egress: a running or paused sandbox's egress rules replaced, live (nothing restarts;
     * the open connections the new rules refuse are closed). The policy is what a create takes, with the same rules
     * and limits; {@link EgressPolicy#allowByDefault()} with no rules removes every rule. It returns the rules now
     * (every read shows them from then on) and how many connections they closed. A 202 is waited on through GET
     * /v1/sandboxes/requests/sandbox-egress-rules-&lt;id&gt;; {@link #startChangeEgress} does not wait. Sending the
     * same rules again is safe: the same rules twice are one change. The client never sends a change twice by itself.
     *
     * <p>409 egress_change_unavailable ({@link SandboxErrorCodes#EGRESS_CHANGE_UNAVAILABLE}): this platform cannot
     * change a running sandbox's rules yet, and nothing changed: it keeps the rules it was created with, so create a
     * sandbox with the rules you need. 409 egress_change_busy (another change of its rules runs: the error's workflowId
     * is that change's), egress_change_unsupported (it started before its rules could be changed while it runs),
     * egress_not_filtered, sandbox_suspended (resume it first), sandbox_changing (a resize, a suspend or a resume of it
     * runs: try again in a moment), sandbox_ending, sandbox_not_running; 400 egress_rules_refused; 502
     * egress_change_outcome_unknown (it may have been made: send the same rules again; until then {@link #get} shows
     * the rules last confirmed).
     */
    public EgressChange changeEgress(String id, EgressPolicy egress, WaitOptions opts) {
        Started<EgressChange> s = startChangeEgress(id, egress);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.egress() == null) {
            throw endedWithout(200, s.pending().workflowId(), "redu ended the change of egress rules without the rules.");
        }
        return st.egress();
    }

    /** Sends PUT /v1/sandboxes/{id}/egress and does not wait: the rules now (200), or the 202's request. */
    public Started<EgressChange> startChangeEgress(String id, EgressPolicy egress) {
        if (egress == null) {
            throw new IllegalArgumentException(
                    "redu: a change of egress rules needs the rules (EgressPolicy.allowByDefault() removes every rule)");
        }
        String path = "/v1/sandboxes/" + seg(id, "id") + "/egress";
        Answer a;
        try {
            a = t.request("PUT", path, egress.toJson(), null);
        } catch (ReduException e) {
            // one change of a sandbox's rules at a time, under one workflow id
            if (e.is(SandboxErrorCodes.EGRESS_CHANGE_BUSY)) {
                throw e.withWorkflowId("sandbox-egress-rules-" + id);
            }
            throw e;
        }
        EgressChange r = decodeEgressChange(a);
        if (r != null) {
            return Started.done(r);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "PUT", path, "the change of egress rules");
    }

    private Started<SandboxState> startState(String id, String action) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/" + action;
        // No body: the route takes none.
        Answer a = t.request("POST", path, null, null);
        if (a.status() == 200) {
            SandboxState r = decodeState(a);
            if (r != null) {
                return Started.done(r);
            }
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the " + action);
    }

    // ---------------------------------------------------------------------------------------------------------
    // files

    /** A path in the sandbox, as the files routes take it: absolute, at most 4096 characters, no NUL. */
    private static String fileRoute(String id, String path) {
        String pid = seg(id, "id");
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("redu: path must be an absolute path, starting with /");
        }
        if (path.length() > 4096) {
            throw new IllegalArgumentException("redu: path must be at most 4096 characters");
        }
        if (path.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("redu: path must not contain a NUL character");
        }
        return "/v1/sandboxes/" + pid + "/files?path=" + escape(path);
    }

    private static ReduException fileReadUnexpected(Answer a, String route) {
        return ReduException.builder(a.status(), ReduException.UNEXPECTED_ANSWER,
                "redu answered HTTP " + a.status() + " to the file's read, which this client does not recognise.")
                .request("GET", route).build();
    }

    /**
     * Sends GET /v1/sandboxes/{id}/files?path=: a whole file of at most 8 MiB. A longer one is 413 file_too_large
     * (its message says the size): read it with {@link #readLargeFile}, {@link #readFileRanges} or
     * {@link #readFileRange}. 404 file_not_found when the sandbox has no such file. Not sent again by the client on a
     * lost answer.
     */
    public byte[] readFile(String id, String path) {
        String route = fileRoute(id, path);
        Answer a = t.send("GET", route, Payload.RAW_ANSWER, null);
        if (a.status() == 200 || a.status() == 206) {
            return a.body();
        }
        throw fileReadUnexpected(a, route);
    }

    /**
     * Sends GET /v1/sandboxes/{id}/files?path= with a Range: length bytes from offset (to the end when length is 0),
     * at most 8 MiB per answer: a longer range is answered with its first 8 MiB, so read {@link FileRange#next()} to
     * see where the part ended. 416 range_not_satisfiable when offset is at or past the end of the file.
     */
    public FileRange readFileRange(String id, String path, long offset, long length) {
        String route = fileRoute(id, path);
        if (offset < 0 || length < 0) {
            throw new IllegalArgumentException("redu: offset and length cannot be negative");
        }
        String rng = "bytes=" + offset + "-" + (length > 0 ? String.valueOf(offset + length - 1) : "");
        Answer a = t.send("GET", route, Payload.RAW_ANSWER, Map.of("Range", rng));
        if (a.status() == 200) {
            long n = a.body().length;
            return new FileRange(a.body(), 0, n, n);
        }
        if (a.status() == 206) {
            long first = offset;
            long size = -1;
            Matcher m = CONTENT_RANGE.matcher(a.header("Content-Range").trim());
            if (m.matches()) {
                first = Long.parseLong(m.group(1));
                if (!m.group(3).equals("*")) {
                    size = Long.parseLong(m.group(3));
                }
            }
            return new FileRange(a.body(), first, first + a.body().length, size);
        }
        throw fileReadUnexpected(a, route);
    }

    /** {@link #readFileRanges(String, String, FileReadOptions, Consumer)} from the start. */
    public void readFileRanges(String id, String path, Consumer<FileRange> fn) {
        readFileRanges(id, path, null, fn);
    }

    /**
     * Reads a file of any size part by part (at most chunkBytes, 8 MiB, per request) from offset, and hands each part
     * to fn as it comes, so a large file never has to be held whole. It ends at the end of the file (its size, an
     * empty part, or a 416 past the end), or with what fn throws. An empty file calls fn never.
     */
    public void readFileRanges(String id, String path, FileReadOptions opts, Consumer<FileRange> fn) {
        long offset = opts == null ? 0 : opts.offset;
        long chunk = opts == null ? 0 : opts.chunkBytes;
        if (offset < 0 || chunk < 0) {
            throw new IllegalArgumentException("redu: offset and chunkBytes cannot be negative");
        }
        if (chunk == 0 || chunk > FILE_READ_MAX_BYTES) {
            chunk = FILE_READ_MAX_BYTES;
        }
        while (true) {
            FileRange part;
            try {
                part = readFileRange(id, path, offset, chunk);
            } catch (ReduException e) {
                // The range starts at or after the end of the file: it has been read to its end.
                if (e.status() == 416) {
                    return;
                }
                throw e;
            }
            if (part.data().length == 0) {
                return;
            }
            fn.accept(part);
            if (part.next() <= offset || (part.size() >= 0 && part.next() >= part.size())) {
                return;
            }
            offset = part.next();
        }
    }

    /** {@link #readLargeFile(String, String, OutputStream, FileReadOptions)} from the start. */
    public long readLargeFile(String id, String path, OutputStream out) throws IOException {
        return readLargeFile(id, path, out, null);
    }

    /**
     * Reads a file of any size in ranges ({@link #readFileRanges}) and writes it to out, returning how many bytes it
     * wrote. It does not close out.
     */
    public long readLargeFile(String id, String path, OutputStream out, FileReadOptions opts) throws IOException {
        long[] n = {0};
        try {
            readFileRanges(id, path, opts, p -> {
                try {
                    out.write(p.data());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                n[0] += p.data().length;
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return n[0];
    }

    /** {@link #writeFile(String, String, byte[], WriteFileOptions)} with the sandbox's own permission bits. */
    public WrittenFile writeFile(String id, String path, byte[] data) {
        return writeFile(id, path, data, null);
    }

    /**
     * Sends PUT /v1/sandboxes/{id}/files?path=: data written to path, replacing a file that is there and creating
     * missing parent folders; opts.mode sets its permission bits. At most {@link #FILE_WRITE_MAX_BYTES} (12517376): a
     * larger file is refused before anything is sent. Not sent again by the client on a lost answer (writing the same
     * bytes again is safe).
     */
    public WrittenFile writeFile(String id, String path, byte[] data, WriteFileOptions opts) {
        String route = fileRoute(id, path);
        byte[] body = data == null ? new byte[0] : data;
        if (body.length > FILE_WRITE_MAX_BYTES) {
            throw new IllegalArgumentException("redu: a file written to a sandbox is at most " + FILE_WRITE_MAX_BYTES
                    + " bytes; this one is " + body.length);
        }
        if (opts != null && opts.mode != null && !opts.mode.isEmpty()) {
            if (!MODE.matcher(opts.mode).matches()) {
                throw new IllegalArgumentException(
                        "redu: mode must be 3 or 4 octal digits, such as \"644\" or \"0755\"");
            }
            route += "&mode=" + opts.mode;
        }
        Answer a = t.send("PUT", route, new Payload(body, "application/octet-stream", false), null);
        if (a.status() == 200) {
            ObjectNode m = Json.object(a.body());
            if (m != null && m.has("bytes")) {
                WrittenFile w = Json.decode(m, WrittenFile.class);
                if (w != null) {
                    return w;
                }
            }
        }
        throw Transport.unexpected(a, "PUT", route, "the file's write");
    }

    // ---------------------------------------------------------------------------------------------------------
    // background commands

    private static String commandPath(String id, String commandId) {
        return "/v1/sandboxes/" + seg(id, "id") + "/commands/" + seg(commandId, "commandId");
    }

    /** {@link #startCommand(String, CommandInput, ExecOptions)} with the defaults. */
    public StartedCommand startCommand(String id, CommandInput in) {
        return startCommand(id, in, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/commands: a command started in the background (at most an hour, timeoutMs),
     * returned at once with its state. Read its output with {@link #getCommand}, {@link #followCommand} or
     * {@link #waitForCommand}; end it with {@link #stopCommand}. At most 16 run at once per sandbox (429
     * sandbox_busy).
     *
     * <p>It is sent within 30 s of its request or never, as with exec, and follows {@link #exec}'s rules for a lost
     * answer and its Idempotency-Key: the same key never starts it twice. Every {@link ReduException} has
     * {@link ReduException#ran()} and {@link ReduException#idempotencyKey()} set.
     */
    public StartedCommand startCommand(String id, CommandInput in, ExecOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/commands";
        if (in == null) {
            throw new IllegalArgumentException("redu: startCommand needs a command: CommandInput.argv or .command");
        }
        Keyed<Command> k = keyed(path, in.toJson(), opts, "startCommand", "the command's start", a -> {
            if (a.status() < 200 || a.status() >= 300) {
                return null;
            }
            return commandOf(a);
        });
        return new StartedCommand(k.value, k.key, k.attempts);
    }

    /** Reads GET /v1/sandboxes/{id}/commands: the running background commands and the last 32 that ended. */
    public List<Command> listCommands(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/commands";
        Answer a = read(path, "the commands");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("commands").isArray()) {
            List<Command> out = new ArrayList<>();
            for (JsonNode n : m.get("commands")) {
                Command c = Json.decode(n, Command.class);
                if (c == null) {
                    throw Transport.unexpected(a, "GET", path, "the commands");
                }
                out.add(c);
            }
            return out;
        }
        throw Transport.unexpected(a, "GET", path, "the commands");
    }

    /** {@link #getCommand(String, String, GetCommandOptions)} from the start of each stream, with no wait. */
    public CommandOutput getCommand(String id, String commandId) {
        return getCommand(id, commandId, null);
    }

    /**
     * Reads GET /v1/sandboxes/{id}/commands/{command_id}: the command and its output past the offsets. With waitMs
     * (up to 20000) redu waits for output past the offsets, or the command's end. Ask again from stdoutNext and
     * stderrNext. 404 command_not_found once it is forgotten (the last 32 ended ones are kept). A read that gets no
     * answer, or 429 sandbox_busy, is read again, up to three times in all (a read changes nothing).
     */
    public CommandOutput getCommand(String id, String commandId, GetCommandOptions opts) {
        String base = commandPath(id, commandId);
        long so = opts == null ? 0 : opts.stdoutOffset;
        long se = opts == null ? 0 : opts.stderrOffset;
        int wait = opts == null ? 0 : opts.waitMs;
        if (so < 0 || se < 0 || wait < 0) {
            throw new IllegalArgumentException("redu: offsets and waitMs cannot be negative");
        }
        List<String> q = new ArrayList<>();
        if (so > 0) {
            q.add("stdout_offset=" + so);
        }
        if (se > 0) {
            q.add("stderr_offset=" + se);
        }
        if (wait > 0) {
            q.add("wait_ms=" + wait);
        }
        String path = q.isEmpty() ? base : base + "?" + String.join("&", q);
        Answer a = read(path, "the command");
        if (a.status() == 200 && commandOf(a) != null) {
            CommandOutput out = Json.decode(Json.object(a.body()), CommandOutput.class);
            if (out != null) {
                return out;
            }
        }
        throw Transport.unexpected(a, "GET", path, "the command");
    }

    /** {@link #stopCommand(String, String, String)} with TERM. */
    public Command stopCommand(String id, String commandId) {
        return stopCommand(id, commandId, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/commands/{command_id}: signal (TERM when null or empty) sent to the command and
     * what it started, answered with its state. Its end then shows in {@link #getCommand}. A command that has ended
     * is answered as it is.
     */
    public Command stopCommand(String id, String commandId, String signal) {
        String base = commandPath(id, commandId);
        String sig = signal == null || signal.isEmpty() ? SIGNAL_TERM : signal;
        if (!SIGNALS.contains(sig)) {
            throw new IllegalArgumentException(
                    "redu: signal must be one of TERM, KILL, INT, HUP, QUIT, USR1, USR2, got \"" + sig + "\"");
        }
        String path = base + "?signal=" + sig;
        Answer a = t.request("DELETE", path, null, null);
        if (a.status() >= 200 && a.status() < 300) {
            Command c = commandOf(a);
            if (c != null) {
                return c;
            }
        }
        throw Transport.unexpected(a, "DELETE", path, "the command's stop");
    }

    /** {@link #followCommand(String, String, FollowOptions, Consumer)} with the defaults. */
    public Command followCommand(String id, String commandId, Consumer<CommandOutput> fn) {
        return followCommand(id, commandId, null, fn);
    }

    /**
     * Reads a background command's output as it comes: {@link #getCommand} again and again from where the last answer
     * ended, each waiting up to waitMs for more, until the command has ended and all its output is read. It hands fn
     * each answer that carries output, and the last one, and returns the command as it ended. It stops at what fn
     * throws. {@link FollowOptions#timeout} stops following with {@link ReduException#WAIT_TIMEOUT} (its details hold
     * the offsets to follow on from) while the command runs on; each read then waits at most the time left.
     */
    public Command followCommand(String id, String commandId, FollowOptions opts, Consumer<CommandOutput> fn) {
        long so = opts == null ? 0 : opts.stdoutOffset;
        long se = opts == null ? 0 : opts.stderrOffset;
        int waitMs = opts == null ? 0 : opts.waitMs;
        Duration timeout = opts == null || opts.timeout == null ? Duration.ZERO : opts.timeout;
        if (so < 0 || se < 0 || waitMs < 0 || timeout.isNegative()) {
            throw new IllegalArgumentException("redu: FollowOptions cannot be negative");
        }
        if (waitMs == 0 || waitMs > COMMAND_WAIT_MAX_MS) {
            waitMs = COMMAND_WAIT_MAX_MS;
        }
        boolean timed = !timeout.isZero();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            // Never wait past the follow's own end: a read waits at most the time that is left of it.
            int wait = waitMs;
            if (timed) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    wait = 0;
                } else {
                    long ms = (left + 999_999) / 1_000_000;
                    if (ms < wait) {
                        wait = (int) ms;
                    }
                }
            }
            CommandOutput out = getCommand(id, commandId,
                    new GetCommandOptions().stdoutOffset(so).stderrOffset(se).waitMs(wait));
            boolean running = out.command().isRunning();
            boolean ready = out.stdoutMore() || out.stderrMore();
            if (!out.stdout().isEmpty() || !out.stderr().isEmpty() || out.stdoutLost() > 0 || out.stderrLost() > 0
                    || !running) {
                fn.accept(out);
            }
            if (out.stdoutNext() > so) {
                so = out.stdoutNext();
            }
            if (out.stderrNext() > se) {
                se = out.stderrNext();
            }
            if (!running && !ready) {
                return out.command();
            }
            if (!ready && timed && System.nanoTime() - deadline >= 0) {
                ObjectNode details = Json.MAPPER.createObjectNode().put("stdout_offset", so).put("stderr_offset", se);
                throw ReduException.builder(200, ReduException.WAIT_TIMEOUT,
                        "The command was still running after " + Transport.human(timeout) + " of following it.")
                        .hint("It runs on. Follow it again from stdoutOffset " + so + " and stderrOffset " + se
                                + ", or stop it with stopCommand.")
                        .request("GET", commandPath(id, commandId)).details(details).build();
            }
        }
    }

    /** {@link #waitForCommand(String, String, FollowOptions)} with the defaults. */
    public CommandEnd waitForCommand(String id, String commandId) {
        return waitForCommand(id, commandId, null);
    }

    /**
     * Follows a command ({@link #followCommand}) to its end, with its output joined. The sandbox keeps the last 1 MiB
     * of each stream, so output written faster than it is read can be lost: stdoutLost and stderrLost count it.
     */
    public CommandEnd waitForCommand(String id, String commandId, FollowOptions opts) {
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        long[] lost = {0, 0};
        Command c = followCommand(id, commandId, opts, o -> {
            stdout.append(o.stdout());
            stderr.append(o.stderr());
            lost[0] += o.stdoutLost();
            lost[1] += o.stderrLost();
        });
        return new CommandEnd(c, stdout.toString(), stderr.toString(), lost[0], lost[1]);
    }

    // ---------------------------------------------------------------------------------------------------------
    // snapshots

    /** {@link #takeSnapshot(String, String, CreateOptions)} with no name and the defaults. */
    public SandboxSnapshot takeSnapshot(String id) {
        return takeSnapshot(id, null, null);
    }

    /** {@link #takeSnapshot(String, String, CreateOptions)} with the defaults. */
    public SandboxSnapshot takeSnapshot(String id, String name) {
        return takeSnapshot(id, name, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/snapshots: a snapshot of a running or paused sandbox (its files, memory and
     * running programs), returned once it is taken (201). The sandbox pauses for about a second while it is written.
     * The snapshot is kept until it is deleted, also after the sandbox is gone. name is optional (1 to 255
     * characters). A 202 is waited on through GET /v1/sandboxes/requests/{workflow_id}, as a create's;
     * {@link #startTakeSnapshot} does not wait.
     *
     * <p>A take is never sent again by this client: one whose answer was lost may have taken the snapshot.
     * {@link SandboxErrorCodes#SNAPSHOT_NOT_TAKEN} says nothing was kept (taking it again is safe);
     * {@link SandboxErrorCodes#SNAPSHOT_OUTCOME_UNKNOWN}, a lost answer ({@link ReduException#NETWORK_ERROR}) and a
     * {@link ReduException#WAIT_TIMEOUT} say it may exist: list the snapshots before taking another. 409
     * snapshot_in_progress while a take of the same sandbox runs, sandbox_busy_for_snapshot,
     * snapshot_not_possible, snapshot_limit_reached.
     */
    public SandboxSnapshot takeSnapshot(String id, String name, CreateOptions opts) {
        Started<SandboxSnapshot> s = startTakeSnapshot(id, name, opts);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), opts == null ? null : opts.waitTimeout);
        if (st.snapshot() == null) {
            throw endedWithout(201, s.pending().workflowId(), "redu ended the snapshot's take without a snapshot.");
        }
        return st.snapshot();
    }

    /**
     * Sends POST /v1/sandboxes/{id}/snapshots and does not wait: the snapshot (201), or the 202's request
     * ("sandbox-snapshot-&lt;id&gt;"). name may be null.
     */
    public Started<SandboxSnapshot> startTakeSnapshot(String id, String name, CreateOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/snapshots";
        // No body without a name: the route takes none as no name.
        ObjectNode body = name == null || name.isEmpty() ? null : Json.MAPPER.createObjectNode().put("name", name);
        Answer a = t.request("POST", path, body, keyHeader(opts == null ? null : opts.idempotencyKey));
        SandboxSnapshot snap = decodeSnapshot(a, 201);
        if (snap != null) {
            return Started.done(snap);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the snapshot's take");
    }

    /** Reads GET /v1/sandboxes/snapshots: your snapshots, oldest first, each with its status. */
    public List<SandboxSnapshot> listSnapshots() {
        String path = "/v1/sandboxes/snapshots";
        Answer a = read(path, "the snapshots");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("snapshots").isArray()) {
            List<SandboxSnapshot> out = new ArrayList<>();
            for (JsonNode n : m.get("snapshots")) {
                SandboxSnapshot x = Json.decode(n, SandboxSnapshot.class);
                if (x == null) {
                    throw Transport.unexpected(a, "GET", path, "the snapshots");
                }
                out.add(x);
            }
            return out;
        }
        throw Transport.unexpected(a, "GET", path, "the snapshots");
    }

    /** Reads GET /v1/sandboxes/snapshots/{snapshot_id}: one snapshot. 404 snapshot_not_found. */
    public SandboxSnapshot getSnapshot(String snapshotId) {
        String path = "/v1/sandboxes/snapshots/" + seg(snapshotId, "snapshotId");
        Answer a = read(path, "the snapshot");
        SandboxSnapshot snap = decodeSnapshot(a, 200);
        if (snap == null) {
            throw Transport.unexpected(a, "GET", path, "the snapshot");
        }
        return snap;
    }

    /** {@link #deleteSnapshot(String, WaitOptions)} with the defaults. */
    public void deleteSnapshot(String snapshotId) {
        deleteSnapshot(snapshotId, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/snapshots/{snapshot_id} and returns once the snapshot is gone (204). A 202 is waited
     * on; {@link #startDeleteSnapshot} does not wait. Sandboxes made from it keep running. 409 snapshot_deleting while
     * it is still being taken or another delete holds it: try again in a minute.
     */
    public void deleteSnapshot(String snapshotId, WaitOptions opts) {
        Started<Void> s = startDeleteSnapshot(snapshotId);
        if (!s.isDone()) {
            waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        }
    }

    /** Sends DELETE /v1/sandboxes/snapshots/{snapshot_id} and does not wait: done (204), or the 202's request. */
    public Started<Void> startDeleteSnapshot(String snapshotId) {
        // No body: the route refuses any field.
        return noContent("DELETE", "/v1/sandboxes/snapshots/" + seg(snapshotId, "snapshotId"), "the snapshot's delete");
    }

    // ---------------------------------------------------------------------------------------------------------
    // fork

    /** {@link #fork(String, ForkInput, CreateOptions)} with every default. */
    public Sandbox fork(String id) {
        return fork(id, null, null);
    }

    /** {@link #fork(String, ForkInput, CreateOptions)} with the defaults. */
    public Sandbox fork(String id, ForkInput in) {
        return fork(id, in, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/fork: a NEW sandbox that is a running copy of a running or paused one as it is now
     * (its files, memory and running programs), at its template and size, public when it is, with the original's
     * egress rules. It returns the copy once it runs (201): its own id, forkedFrom the original. The original goes on,
     * pausing a moment while its memory is copied. Programs keep running in the copy, so what they do outside happens
     * twice. The copy is billed as any sandbox. A 202 is waited on, as a create's; {@link #startFork} does not wait.
     *
     * <p>A fork is never sent again by this client: one whose answer was lost may still make the copy, and a second
     * fork makes a second copy ({@link #list} shows the first once it runs). See {@link CreateOptions#idempotencyKey}.
     * 409 fork_not_now (a command or a file transfer runs in it), fork_unsupported, sandbox_not_running; 503
     * fork_no_room.
     */
    public Sandbox fork(String id, ForkInput in, CreateOptions opts) {
        Started<Sandbox> s = startFork(id, in, opts);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), opts == null ? null : opts.waitTimeout);
        if (st.sandbox() == null) {
            throw endedWithout(201, s.pending().workflowId(), "redu ended the fork without a sandbox.");
        }
        return st.sandbox();
    }

    /**
     * Sends POST /v1/sandboxes/{id}/fork and does not wait: the copy (201), or the 202's request
     * ("sandbox-fork-&lt;uuid&gt;"). in may be null for every default.
     */
    public Started<Sandbox> startFork(String id, ForkInput in, CreateOptions opts) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/fork";
        Answer a = t.request("POST", path, in == null ? null : in.toJson(),
                keyHeader(opts == null ? null : opts.idempotencyKey));
        Sandbox sb = decodeSandbox(a, 201);
        if (sb != null) {
            return Started.done(sb);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the fork");
    }

    // ---------------------------------------------------------------------------------------------------------
    // the connection log (egress)

    /** {@link #egressLog(String, long, int)} from the start, with redu's default limit (200). */
    public EgressLog egressLog(String id) {
        return egressLog(id, 0, 0);
    }

    /**
     * Reads GET /v1/sandboxes/{id}/egress/log once: the sandbox's outbound connections after since (0, or the
     * nextSince of the last page), at most limit events (1 to 500; 0 for redu's default, 200). Each connection it
     * opened, whether a rule denied it (and which), the bytes each way once it closed, and connections refused before
     * any rule. Ask again from nextSince while more is true, or use {@link #readEgressLog}. A read that answers 202,
     * gets no answer, or is busy is read again, up to three times in all (a read changes nothing).
     */
    public EgressLog egressLog(String id, long since, int limit) {
        String base = "/v1/sandboxes/" + seg(id, "id") + "/egress/log";
        if (since < 0 || limit < 0) {
            throw new IllegalArgumentException("redu: since and limit cannot be negative");
        }
        List<String> q = new ArrayList<>();
        if (since > 0) {
            q.add("since=" + since);
        }
        if (limit > 0) {
            q.add("limit=" + limit);
        }
        String path = q.isEmpty() ? base : base + "?" + String.join("&", q);
        Answer a = read(path, "the connection log");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("events").isArray() && m.path("next_since").isIntegralNumber()) {
            EgressLog log = Json.decode(m, EgressLog.class);
            if (log != null) {
                return log;
            }
        }
        throw Transport.unexpected(a, "GET", path, "the connection log");
    }

    /** {@link #readEgressLog(String, EgressLogOptions, Consumer)} from the start of the log. */
    public long readEgressLog(String id, Consumer<EgressEvent> fn) {
        return readEgressLog(id, null, fn);
    }

    /**
     * Reads a sandbox's connection log from opts.since to its end, page after page ({@link #egressLog}), and hands
     * each event to fn in order. It returns the nextSince to read from later, for what comes after.
     *
     * <p>It reads on from each page's nextSince while redu says more may follow, so a page that comes back empty
     * with more true (its records were a command's, not connections) does not end it. It ends at a page that says no
     * more, or at a nextSince that does not move past the since it asked from: it never asks the same since twice,
     * and never hands fn an event at or before the since of its page. It stops at what fn throws.
     */
    public long readEgressLog(String id, EgressLogOptions opts, Consumer<EgressEvent> fn) {
        long since = opts == null ? 0 : opts.since;
        int limit = opts == null ? 0 : opts.limit;
        if (since < 0 || limit < 0) {
            throw new IllegalArgumentException("redu: EgressLogOptions cannot be negative");
        }
        while (true) {
            EgressLog page = egressLog(id, since, limit);
            for (EgressEvent e : page.events()) {
                if (e.seq() > since) {
                    fn.accept(e);
                }
            }
            if (page.nextSince() <= since) {
                return since;
            }
            since = page.nextSince();
            if (!page.more()) {
                return since;
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // the audit log

    /** {@link #auditLog(String, AuditLogOptions)} from the start, every kind, with redu's default limit (200). */
    public AuditLog auditLog(String id) {
        return auditLog(id, null);
    }

    /**
     * Reads GET /v1/sandboxes/{id}/audit once: the sandbox's own event log after opts.since (0, or the nextSince of the
     * last page), at most opts.limit events (1 to 500; 0 for redu's default, 200), of opts.kinds (every kind when
     * none), oldest first.
     *
     * <p>The log holds each command sent through the API, each file read or write through the API, the sandbox's
     * outbound connections, the programs started and ended inside it as it reports them, the rule decisions that
     * refuse something, and the machine's own life; never a command's env, its output or a file's content. Each event
     * is passed on as redu answered it ({@link AuditEvent}: the record, its text, its prev and h), so that
     * {@link AuditChain} can check the chain: read without kinds for that. The answer is read by the client's own
     * JSON reader, so a record keeps its exact text. Read only while the sandbox exists.
     *
     * <p>A read changes nothing: one that answers 202, gets no answer, or is refused 429 too_many_log_reads (at most 2
     * reads of your account's logs run at once; asked again after its Retry-After) is read again, up to three times in
     * all. 502 event_log_unreadable: the log cannot be read past this since.
     */
    public AuditLog auditLog(String id, AuditLogOptions opts) {
        String path = auditLogPath(id, opts == null ? 0 : opts.since, opts == null ? 0 : opts.limit,
                opts == null ? List.of() : opts.kinds);
        Answer a = read(path, "the audit log");
        AuditLog log = null;
        if (a.status() == 200) {
            try {
                log = AuditLog.parse(AuditJson.utf8(a.body()));
            } catch (IllegalArgumentException e) {
                log = null;
            }
        }
        if (log == null) {
            throw Transport.unexpected(a, "GET", path, "the audit log");
        }
        return log;
    }

    /** {@link #readAuditLog(String, AuditLogOptions, Consumer)} from the start of the log, every kind. */
    public long readAuditLog(String id, Consumer<AuditEvent> fn) {
        return readAuditLog(id, null, fn);
    }

    /**
     * Reads a sandbox's audit log from opts.since to its end, page after page ({@link #auditLog}), and hands each event
     * to fn in order, as {@link #readEgressLog} reads the connection log. It returns the nextSince to read from later.
     * It reads on while redu says more may follow, ends at a page that says no more or at a nextSince that does not
     * move past the since it asked from (it never asks the same since twice), and never hands fn an event at or before
     * the since of its page. It stops at what fn throws ({@link AuditChainException} from {@code chain::add}).
     */
    public long readAuditLog(String id, AuditLogOptions opts, Consumer<AuditEvent> fn) {
        long since = opts == null ? 0 : opts.since;
        int limit = opts == null ? 0 : opts.limit;
        List<String> kinds = opts == null ? List.of() : opts.kinds;
        if (since < 0 || limit < 0) {
            throw new IllegalArgumentException("redu: AuditLogOptions cannot be negative");
        }
        while (true) {
            AuditLog page = auditLog(id, new AuditLogOptions().since(since).limit(limit)
                    .kind(kinds.toArray(new String[0])));
            for (AuditEvent e : page.events()) {
                if (e.seq() > since) {
                    fn.accept(e);
                }
            }
            if (page.nextSince() <= since) {
                return since;
            }
            since = page.nextSince();
            if (!page.more()) {
                return since;
            }
        }
    }

    private static String auditLogPath(String id, long since, int limit, List<String> kinds) {
        String base = "/v1/sandboxes/" + seg(id, "id") + "/audit";
        if (since < 0 || limit < 0) {
            throw new IllegalArgumentException("redu: since and limit cannot be negative");
        }
        List<String> q = new ArrayList<>();
        if (since > 0) {
            q.add("since=" + since);
        }
        if (limit > 0) {
            q.add("limit=" + limit);
        }
        if (!kinds.isEmpty()) {
            q.add("kind=" + escape(String.join(",", kinds)));
        }
        return q.isEmpty() ? base : base + "?" + String.join("&", q);
    }

    // ---------------------------------------------------------------------------------------------------------
    // lifecycle: the idle pause, the end and the spend cap in one place

    /**
     * Reads GET /v1/sandboxes/{id}/lifecycle: what puts the sandbox to sleep and what ends it: its idle pause
     * (idlePauseS, and whether it can be changed now), its end (expiresAt, maxExpiresAt), and its spend against its cap
     * (spend, maxSpend, and the API key's monthly cap). A read: a 202 or a lost answer is read again (still_pending
     * after three tries). 404 sandbox_not_found.
     */
    public SandboxLifecycle getLifecycle(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/lifecycle";
        Answer a = read(path, "the sandbox's lifecycle");
        SandboxLifecycle l = a.status() == 200 ? decodeLifecycle(Json.object(a.body())) : null;
        if (l == null) {
            throw Transport.unexpected(a, "GET", path, "the sandbox's lifecycle");
        }
        return l;
    }

    /** {@link #setLifecycle(String, LifecycleInput, WaitOptions)} with the defaults. */
    public LifecycleChanged setLifecycle(String id, LifecycleInput in) {
        return setLifecycle(id, in, null);
    }

    /**
     * Sends PUT /v1/sandboxes/{id}/lifecycle: what ends the sandbox, changed in one place, each field by its own rule,
     * a field left unset staying as it is: timeoutS as {@link #extend} does (it never shortens its life, and never gives
     * no end: {@link #extend} with {@link #NO_END} does that), maxSpend a new cap above what it has cost so far
     * (removeMaxSpend removes it), idlePauseS a new idle pause (0 never pauses it).
     * It returns the lifecycle after the change and what it changed. A 202 is waited on through GET
     * /v1/sandboxes/requests/sandbox-lifecycle-&lt;id&gt;; {@link #startSetLifecycle} does not wait.
     *
     * <p>Sending the same change again is safe; the client never sends it twice by itself, and never with an
     * Idempotency-Key. One change of a sandbox's lifecycle runs at a time: 409 lifecycle_busy (the error's workflowId is
     * the change under way). 409 max_spend_below_spend, idle_pause_not_changeable, idle_pause_change_unsupported,
     * sandbox_deleting; 402 max_spend_reached, spend_cap_reached; 502 idle_pause_outcome_unknown; 503
     * usage_not_current. The free sandbox costs nothing, so a maxSpend or removeMaxSpend for it is refused (403
     * free_sandbox_options). A change that failed after its idle pause or its cap was applied says so in the error
     * ({@link LifecycleChanges#appliedOf}).
     */
    public LifecycleChanged setLifecycle(String id, LifecycleInput in, WaitOptions opts) {
        Started<LifecycleChanged> s = startSetLifecycle(id, in);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.lifecycle() == null) {
            throw endedWithout(200, s.pending().workflowId(),
                    "redu ended the lifecycle change without the sandbox's lifecycle.");
        }
        return st.lifecycle();
    }

    /**
     * Sends PUT /v1/sandboxes/{id}/lifecycle and does not wait: the lifecycle after the change (200), or the 202's
     * request ("sandbox-lifecycle-&lt;id&gt;").
     */
    public Started<LifecycleChanged> startSetLifecycle(String id, LifecycleInput in) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/lifecycle";
        if (in == null) {
            throw new IllegalArgumentException(
                    "redu: a lifecycle change needs timeoutS, maxSpend, removeMaxSpend or idlePauseS");
        }
        ObjectNode body = in.toJson();
        Answer a;
        try {
            a = t.request("PUT", path, body, null);
        } catch (ReduException e) {
            // one change of a sandbox's lifecycle at a time, under one workflow id
            if (e.is(SandboxErrorCodes.LIFECYCLE_BUSY)) {
                throw e.withWorkflowId("sandbox-lifecycle-" + id);
            }
            throw e;
        }
        LifecycleChanged r = a.status() == 200 ? decodeLifecycleChanged(a) : null;
        if (r != null) {
            return Started.done(r);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "PUT", path, "the lifecycle change");
    }

    // ---------------------------------------------------------------------------------------------------------
    // the account's limits and its ended sandboxes

    /**
     * Reads GET /v1/sandboxes/limits: the account's sandbox limits (sandboxes, vCPUs, memory, disk, snapshots), what
     * counts against them now and what is left; from the API of 1 Dec 2026 also how long its sandboxes may live
     * (maxLifetimeS), whether it may ask for a sandbox with no end (noEnd), and its free sandbox's hours (freeSandbox),
     * each null when redu leaves it out. A read: a 202 or a lost answer is read again.
     */
    public SandboxLimits limits() {
        String path = "/v1/sandboxes/limits";
        Answer a = read(path, "the sandbox limits");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("limits").isObject() && m.path("used").isObject()) {
            SandboxLimits l = Json.decode(m, SandboxLimits.class);
            if (l != null) {
                return l;
            }
        }
        throw Transport.unexpected(a, "GET", path, "the sandbox limits");
    }

    /** {@link #listEnded(EndedListOptions)}: the first page, with redu's default size (50). */
    public EndedSandboxPage listEnded() {
        return listEnded(null);
    }

    /**
     * Reads GET /v1/sandboxes?state=ended: one page of the sandboxes that ended in the last 7 days, newest end first,
     * from redu's own record: each with when and why it ended and what it cost. opts.limit 1 to
     * {@link #ENDED_PAGE_MAX_LIMIT} (0: redu's 50); opts.cursor the last page's nextCursor, which is null on the last
     * page. A read: a 202 or a lost answer is read again.
     */
    public EndedSandboxPage listEnded(EndedListOptions opts) {
        int limit = opts == null ? 0 : opts.limit;
        String cursor = opts == null ? null : opts.cursor;
        if (limit < 0) {
            throw new IllegalArgumentException("redu: limit cannot be negative");
        }
        if (cursor != null && cursor.isEmpty()) {
            throw new IllegalArgumentException("redu: cursor must be the nextCursor of the last page");
        }
        List<String> q = new ArrayList<>(List.of("state=ended"));
        if (limit > 0) {
            q.add("limit=" + limit);
        }
        if (cursor != null) {
            q.add("cursor=" + escape(cursor));
        }
        String path = "/v1/sandboxes?" + String.join("&", q);
        Answer a = read(path, "the ended sandboxes");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("sandboxes").isArray()) {
            List<EndedSandbox> out = new ArrayList<>();
            for (JsonNode n : m.get("sandboxes")) {
                EndedSandbox x = Json.decode(n, EndedSandbox.class);
                if (x == null) {
                    throw Transport.unexpected(a, "GET", path, "the ended sandboxes");
                }
                out.add(x);
            }
            return new EndedSandboxPage(out, Json.string(m, "next_cursor"));
        }
        throw Transport.unexpected(a, "GET", path, "the ended sandboxes");
    }

    /**
     * Reads GET /v1/sandboxes/{id}?state=ended: one sandbox of yours that ended in the last 7 days. 404
     * sandbox_not_found otherwise, a live one included.
     */
    public EndedSandbox getEnded(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "?state=ended";
        Answer a = read(path, "the ended sandbox");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && Json.hasString(m, "id")) {
            EndedSandbox e = Json.decode(m, EndedSandbox.class);
            if (e != null) {
                return e;
            }
        }
        throw Transport.unexpected(a, "GET", path, "the ended sandbox");
    }

    // ---------------------------------------------------------------------------------------------------------
    // templates built from container images

    /** {@link #buildTemplate(TemplateBuildInput, WaitOptions)} with the defaults. */
    public TemplateBuild buildTemplate(TemplateBuildInput in) {
        return buildTemplate(in, null);
    }

    /**
     * Sends POST /v1/sandboxes/templates/builds: a private template of your account built from a container image. It
     * returns the build ({@link TemplateBuild#QUEUED}) once redu has accepted it; it then goes on by itself to
     * {@link TemplateBuild#DONE}, with its templateId, or {@link TemplateBuild#FAILED}, with its error:
     * {@link #getTemplateBuild} reads it with its log. A 202 is waited on through GET
     * /v1/sandboxes/requests/sandbox-template-build-&lt;uuid&gt;; {@link #startBuildTemplate} does not wait. Once it is
     * done, {@code CreateSandboxInput.of(build.templateId())} makes sandboxes from it.
     *
     * <p>A built template is billed as stored data, as a snapshot is, from when its build is done until
     * {@link #deleteTemplate} deletes it; the build itself costs nothing. The registry credentials are sent once, for
     * this build, and never shown by this client. One build runs at a time per account (409
     * template_build_in_progress), so a repeat never starts two; the client never repeats it by itself, and sends no
     * Idempotency-Key. 409 template_name_taken, template_limit_reached, template_builds_unavailable; 429
     * template_build_rate_limited (never sent again by the client: it is not the generic rate_limited); 400
     * template_build_refused; 402 spend_cap_reached.
     */
    public TemplateBuild buildTemplate(TemplateBuildInput in, WaitOptions opts) {
        Started<TemplateBuild> s = startBuildTemplate(in);
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.build() == null) {
            throw endedWithout(201, s.pending().workflowId(), "redu ended the template build's start without the build.");
        }
        return st.build();
    }

    /**
     * Sends POST /v1/sandboxes/templates/builds and does not wait: the build (201), or the 202's request
     * ("sandbox-template-build-&lt;uuid&gt;").
     */
    public Started<TemplateBuild> startBuildTemplate(TemplateBuildInput in) {
        if (in == null) {
            throw new IllegalArgumentException("redu: a template build needs a name and an image (TemplateBuildInput.of)");
        }
        String path = "/v1/sandboxes/templates/builds";
        Answer a = t.request("POST", path, in.toJson(), null);
        TemplateBuild b = a.status() == 201 ? decodeBuild(Json.object(a.body())) : null;
        if (b != null) {
            return Started.done(b);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, "POST", path, "the template build");
    }

    /** Reads GET /v1/sandboxes/templates/builds: your template builds, newest first, as redu last recorded them. */
    public List<TemplateBuild> listTemplateBuilds() {
        String path = "/v1/sandboxes/templates/builds";
        Answer a = read(path, "the template builds");
        ObjectNode m = Json.object(a.body());
        if (a.status() == 200 && m != null && m.path("builds").isArray()) {
            List<TemplateBuild> out = new ArrayList<>();
            for (JsonNode n : m.get("builds")) {
                TemplateBuild b = decodeBuild(n);
                if (b == null) {
                    throw Transport.unexpected(a, "GET", path, "the template builds");
                }
                out.add(b);
            }
            return out;
        }
        throw Transport.unexpected(a, "GET", path, "the template builds");
    }

    /**
     * Reads GET /v1/sandboxes/templates/builds/{build_id}: one build as it is now, with its log. 404
     * template_build_not_found.
     */
    public TemplateBuild getTemplateBuild(String buildId) {
        String path = "/v1/sandboxes/templates/builds/" + seg(buildId, "buildId");
        Answer a = read(path, "the template build");
        TemplateBuild b = a.status() == 200 ? decodeBuild(Json.object(a.body())) : null;
        if (b == null) {
            throw Transport.unexpected(a, "GET", path, "the template build");
        }
        return b;
    }

    /**
     * Sends DELETE /v1/sandboxes/templates/builds/{build_id}: a build still running is cancelled
     * ({@link TemplateBuildCancel#CANCELLING}: it stops at its next step, cleans up and then reads failed; cancel it
     * again to forget it), one that is registering its template can no longer be stopped
     * ({@link TemplateBuildCancel#FINISHING}), and one that ended is forgotten ({@link TemplateBuildCancel#FORGOTTEN}:
     * no longer listed; the template it made stays, billed until {@link #deleteTemplate} deletes it).
     * {@link TemplateBuildCancel#PENDING}: redu had no answer within its wait; cancel it again in a moment
     * ({@link #listTemplateBuilds} shows the build until it is forgotten). 404 template_build_not_found.
     */
    public TemplateBuildCancel cancelTemplateBuild(String buildId) {
        String path = "/v1/sandboxes/templates/builds/" + seg(buildId, "buildId");
        Answer a = t.request("DELETE", path, null, null);
        if (a.status() == 204) {
            return new TemplateBuildCancel(buildId, TemplateBuildCancel.FORGOTTEN, null, null, null);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return new TemplateBuildCancel(buildId, TemplateBuildCancel.PENDING, p.message(), null, p.workflowId());
        }
        ObjectNode m = Json.object(a.body());
        if (a.status() == 202 && m != null) {
            String status = Json.string(m, "status");
            if (TemplateBuildCancel.CANCELLING.equals(status) || TemplateBuildCancel.FINISHING.equals(status)) {
                String id = Json.hasString(m, "id") ? Json.string(m, "id") : buildId;
                return new TemplateBuildCancel(id, status, Json.string(m, "message"), Json.string(m, "hint"), null);
            }
        }
        throw Transport.unexpected(a, "DELETE", path, "the template build's cancel");
    }

    /** {@link #deleteTemplate(String, WaitOptions)} with the defaults. */
    public void deleteTemplate(String templateId) {
        deleteTemplate(templateId, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/templates/{template_id}: one of your built templates deleted (its build's
     * templateId), and its storage charge ended. Sandboxes made from it keep running. It returns once it is gone (204);
     * a 202 is waited on through GET /v1/sandboxes/requests/sandbox-template-delete-&lt;template id&gt;-&lt;uuid&gt;;
     * {@link #startDeleteTemplate} does not wait. 404 template_not_found for a template your account did not build; 409
     * template_in_use while snapshots need it (the error's details name them, in "snapshots": delete those first).
     */
    public void deleteTemplate(String templateId, WaitOptions opts) {
        Started<Void> s = startDeleteTemplate(templateId);
        if (!s.isDone()) {
            waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        }
    }

    /** Sends DELETE /v1/sandboxes/templates/{template_id} and does not wait: done (204), or the 202's request. */
    public Started<Void> startDeleteTemplate(String templateId) {
        // No body: the route refuses any field.
        return noContent("DELETE", "/v1/sandboxes/templates/" + seg(templateId, "templateId"), "the template's delete");
    }

    // ---------------------------------------------------------------------------------------------------------
    // secrets bound to hosts

    /** {@link #setSecrets(String, List, WaitOptions)} with the defaults. */
    public SandboxSecrets setSecrets(String id, List<SecretInput> secrets) {
        return setSecrets(id, secrets, null);
    }

    /**
     * Sends PUT /v1/sandboxes/{id}/secrets: the sandbox's secrets bound to hosts replaced by these, values included
     * (a value is never shown back, so a change sends them all; an empty list removes them). It returns the secrets it
     * has now, names and hosts only. A value is never shown by this client, in an answer or an error: a secret it
     * refuses before sending is named by its place and name. A value lives in the sandbox's own memory; to keep the
     * sandbox through the platform's maintenance it is written into the sandbox's saved state on the server it runs
     * on, readable by the platform only, and removed when the sandbox is brought back. A 202 is waited on through GET
     * /v1/sandboxes/requests/sandbox-secrets-&lt;id&gt;; {@link #startSetSecrets} does not wait. Sending the same list
     * again is safe; the client never sends it twice by itself. One change at a time: 409 secrets_change_busy (the
     * error's workflowId is the change under way). 409 secrets_unavailable, secrets_unsupported,
     * secrets_need_egress_filtering, sandbox_not_running; 400 secrets_refused; 502 secrets_failed,
     * secrets_outcome_unknown (send the same list again).
     */
    public SandboxSecrets setSecrets(String id, List<SecretInput> secrets, WaitOptions opts) {
        return waitSecrets(startSetSecrets(id, secrets), opts);
    }

    /** Sends PUT /v1/sandboxes/{id}/secrets and does not wait: the secrets now (200), or the 202's request. */
    public Started<SandboxSecrets> startSetSecrets(String id, List<SecretInput> secrets) {
        String pid = seg(id, "id");
        ObjectNode body = Json.MAPPER.createObjectNode();
        body.set("secrets", secretsJson(secrets));
        return changeSecrets("PUT", pid, id, body);
    }

    /** {@link #removeSecrets(String, WaitOptions)} with the defaults. */
    public SandboxSecrets removeSecrets(String id) {
        return removeSecrets(id, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/secrets: every secret of the sandbox removed. It always works, whatever the
     * account's billing state. Answered and waited on as {@link #setSecrets}; {@link #startRemoveSecrets} does not
     * wait.
     */
    public SandboxSecrets removeSecrets(String id, WaitOptions opts) {
        return waitSecrets(startRemoveSecrets(id), opts);
    }

    /** Sends DELETE /v1/sandboxes/{id}/secrets and does not wait: the secrets now (200), or the 202's request. */
    public Started<SandboxSecrets> startRemoveSecrets(String id) {
        // No body: the route takes none.
        return changeSecrets("DELETE", seg(id, "id"), id, null);
    }

    private SandboxSecrets waitSecrets(Started<SandboxSecrets> s, WaitOptions opts) {
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.secrets() == null) {
            throw endedWithout(200, s.pending().workflowId(), "redu ended the change of secrets without the secrets.");
        }
        return st.secrets();
    }

    private Started<SandboxSecrets> changeSecrets(String method, String pid, String id, ObjectNode body) {
        String path = "/v1/sandboxes/" + pid + "/secrets";
        Answer a;
        try {
            a = t.request(method, path, body, null);
        } catch (ReduException e) {
            // one change of a sandbox's secrets at a time, under one workflow id
            if (e.is(SandboxErrorCodes.SECRETS_CHANGE_BUSY)) {
                throw e.withWorkflowId("sandbox-secrets-" + id);
            }
            throw e;
        }
        SandboxSecrets r = a.status() == 200 ? decodeSecrets(a) : null;
        if (r != null) {
            return Started.done(r);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, method, path, "the change of secrets");
    }

    /**
     * A list of secrets as a body takes it: each one's name, value and hosts. A refusal names the secret by its place
     * and name, never its value.
     */
    static ArrayNode secretsJson(List<SecretInput> secrets) {
        if (secrets == null) {
            throw new IllegalArgumentException("redu: secrets is a list of SecretInput (an empty one removes them all)");
        }
        ArrayNode a = Json.MAPPER.createArrayNode();
        for (int i = 0; i < secrets.size(); i++) {
            SecretInput x = secrets.get(i);
            if (x == null) {
                throw new IllegalArgumentException("redu: secrets[" + i + "] is null");
            }
            String which = "secrets[" + i + "]" + (x.name() == null ? "" : " (" + x.name() + ")");
            if (x.name() == null || x.name().isEmpty()) {
                throw new IllegalArgumentException("redu: " + which + " needs a name");
            }
            if (x.value() == null) {
                throw new IllegalArgumentException("redu: " + which + " needs a value");
            }
            if (x.hosts() == null || x.hosts().stream().anyMatch(h -> h == null)) {
                throw new IllegalArgumentException("redu: " + which + " needs a list of host names");
            }
            ObjectNode o = a.addObject();
            o.put("name", x.name());
            o.put("value", x.value());
            ArrayNode h = o.putArray("hosts");
            x.hosts().forEach(h::add);
        }
        return a;
    }

    // ---------------------------------------------------------------------------------------------------------
    // SSH

    /**
     * Reads GET /v1/sandboxes/{id}/ssh: whether the sandbox's SSH server runs, its authorized keys (type, fingerprint,
     * comment), its host keys with the known_hosts lines that pin them, and how to connect (an ssh_config block and the
     * ssh command). A read: a 202 or a lost answer is read again. 409 ssh_unavailable.
     */
    public SandboxSsh getSsh(String id) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/ssh";
        Answer a = read(path, "the sandbox's SSH");
        SandboxSsh r = a.status() == 200 ? decodeSsh(a) : null;
        if (r == null) {
            throw Transport.unexpected(a, "GET", path, "the sandbox's SSH");
        }
        return r;
    }

    /** {@link #addSshKey(String, String, WaitOptions)} with the defaults. */
    public SandboxSsh addSshKey(String id, String key) {
        return addSshKey(id, key, null);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/ssh/keys: one public key (one line of a .pub file) added, and the sandbox's SSH
     * server started with it (keys only, root). It returns the sandbox's SSH; a key already there is answered as it
     * is. A 202 is waited on through GET /v1/sandboxes/requests/sandbox-ssh-keys-&lt;id&gt;; {@link #startAddSshKey}
     * does not wait. An API key needs sandbox:ssh. 409 ssh_keys_busy (the error's workflowId is the change under way),
     * ssh_unavailable, ssh_unsupported (its template has no SSH server), ssh_keys_revoked; 400 ssh_key_refused; 403
     * denied_by_sandbox_rules; 502 ssh_failed, ssh_outcome_unknown ({@link #getSsh}, then add it again).
     */
    public SandboxSsh addSshKey(String id, String key, WaitOptions opts) {
        return waitSsh(startAddSshKey(id, key), opts);
    }

    /** Sends POST /v1/sandboxes/{id}/ssh/keys and does not wait: the sandbox's SSH (200), or the 202's request. */
    public Started<SandboxSsh> startAddSshKey(String id, String key) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/ssh/keys";
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("redu: key must be one public key: the one line of a .pub file");
        }
        return changeSsh("POST", path, id, Json.MAPPER.createObjectNode().put("key", key));
    }

    /** {@link #removeSshKey(String, String, WaitOptions)} with the defaults. */
    public SandboxSsh removeSshKey(String id, String fingerprint) {
        return removeSshKey(id, fingerprint, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/ssh/keys?fingerprint=: one key removed by its SHA256 fingerprint (as
     * {@link #getSsh} lists it, or ssh-keygen -lf prints it). A key already gone is answered as it is. It always works,
     * whatever the account's billing state. Answered and waited on as {@link #addSshKey}; {@link #startRemoveSshKey}
     * does not wait.
     */
    public SandboxSsh removeSshKey(String id, String fingerprint, WaitOptions opts) {
        return waitSsh(startRemoveSshKey(id, fingerprint), opts);
    }

    /** Sends DELETE /v1/sandboxes/{id}/ssh/keys?fingerprint= and does not wait. */
    public Started<SandboxSsh> startRemoveSshKey(String id, String fingerprint) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/ssh/keys?fingerprint=" + seg(fingerprint, "fingerprint");
        return changeSsh("DELETE", path, id, null);
    }

    /** {@link #removeAllSshKeys(String, WaitOptions)} with the defaults. */
    public SandboxSsh removeAllSshKeys(String id) {
        return removeAllSshKeys(id, null);
    }

    /**
     * Sends DELETE /v1/sandboxes/{id}/ssh/keys?all=true: every key removed and the SSH server stopped, which also ends
     * the SSH sessions open through the platform. It never waits behind another change of the keys. A 202 is waited on
     * through GET /v1/sandboxes/requests/sandbox-ssh-revoke-&lt;id&gt;; {@link #startRemoveAllSshKeys} does not wait.
     */
    public SandboxSsh removeAllSshKeys(String id, WaitOptions opts) {
        return waitSsh(startRemoveAllSshKeys(id), opts);
    }

    /** Sends DELETE /v1/sandboxes/{id}/ssh/keys?all=true and does not wait. */
    public Started<SandboxSsh> startRemoveAllSshKeys(String id) {
        return changeSsh("DELETE", "/v1/sandboxes/" + seg(id, "id") + "/ssh/keys?all=true", id, null);
    }

    private SandboxSsh waitSsh(Started<SandboxSsh> s, WaitOptions opts) {
        if (s.isDone()) {
            return s.value();
        }
        RequestState st = waitForRequest(s.pending().workflowId(), WaitOptions.of(opts));
        if (st.ssh() == null) {
            throw endedWithout(200, s.pending().workflowId(), "redu ended the change of SSH keys without the sandbox's SSH.");
        }
        return st.ssh();
    }

    private Started<SandboxSsh> changeSsh(String method, String path, String id, ObjectNode body) {
        Answer a;
        try {
            a = t.request(method, path, body, null);
        } catch (ReduException e) {
            // one change of a sandbox's SSH keys at a time, under one workflow id
            if (e.is(SandboxErrorCodes.SSH_KEYS_BUSY)) {
                throw e.withWorkflowId("sandbox-ssh-keys-" + id);
            }
            throw e;
        }
        SandboxSsh r = a.status() == 200 ? decodeSsh(a) : null;
        if (r != null) {
            return Started.done(r);
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        throw Transport.unexpected(a, method, path, "the change of SSH keys");
    }

    /** {@link #openSsh(String, int)} with redu's idle timeout. */
    public SshSession openSsh(String id) {
        return openSsh(id, 0);
    }

    /**
     * Sends POST /v1/sandboxes/{id}/ssh: ONE SSH connection to the sandbox through the platform, any live sandbox of
     * yours, private ones included: a websocket url and a one-time token (60 seconds, once), the known_hosts lines to
     * pin, and a ready ssh command for that one connection (it needs websocat). The sandbox's SSH server still asks for
     * one of its keys ({@link #addSshKey}). idleTimeoutS: 60 to 3600 seconds with no byte either way before it closes
     * (0: redu's default). When redu answers 202 (a suspended sandbox is woken first), it keeps no token for later, so
     * the client asks again after the poll interval, up to {@link #SESSION_OPEN_ATTEMPTS} requests in all, then throws
     * {@link ReduException#STILL_PENDING} (status 202); {@link #startOpenSsh} hands the 202 back instead. An API key
     * needs sandbox:ssh_connect. No error of this client ever carries the token. 409 ssh_unavailable,
     * sandbox_not_running.
     */
    public SshSession openSsh(String id, int idleTimeoutS) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/ssh";
        String workflowId = null;
        for (int attempt = 1; attempt <= SESSION_OPEN_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                sleepBefore(path, workflowId);
            }
            Started<SshSession> s = startOpenSsh(id, idleTimeoutS);
            if (s.isDone()) {
                return s.value();
            }
            workflowId = s.pending().workflowId();
        }
        throw sessionStillPending(path, workflowId, "SSH connection");
    }

    /**
     * Sends POST /v1/sandboxes/{id}/ssh once and does not wait: the connection (201), or the 202's
     * {@link PendingRequest}, whose workflowId is not read at /v1/sandboxes/requests: open it again instead. A lost
     * answer is never sent again by this client.
     */
    public Started<SshSession> startOpenSsh(String id, int idleTimeoutS) {
        String path = "/v1/sandboxes/" + seg(id, "id") + "/ssh";
        if (idleTimeoutS < 0) {
            throw new IllegalArgumentException("redu: idleTimeoutS cannot be negative");
        }
        // strict, and no body is fine. No Idempotency-Key: redu never stores this route's answer.
        ObjectNode body = idleTimeoutS == 0 ? null : Json.MAPPER.createObjectNode().put("idle_timeout_s", idleTimeoutS);
        Answer a = t.request("POST", path, body, null);
        if (a.status() == 201) {
            SshSession session = decodeSession(a, SshSession.class);
            if (session != null) {
                return Started.done(session);
            }
        }
        PendingRequest p = pendingOf(a);
        if (p != null) {
            return Started.waiting(p);
        }
        // Never Transport.unexpected: a 201 carries the session's token.
        throw Transport.noSecret(a, "POST", path, "the SSH connection's open");
    }
}

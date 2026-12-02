package cloud.redu.sandbox;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a request that answered 202 is, read from its workflow id, with the longest it can run, as the API limits it.
 * Waiting longer cannot help: the request has ended by then.
 */
public enum RequestKind {
    /** A create (40 minutes at most). A finished one sets {@link RequestState#sandbox()}. */
    CREATE(Duration.ofMinutes(40), null, "sandbox-create-"),
    /** A delete (30 minutes). */
    DELETE(Duration.ofMinutes(30), null, "sandbox-delete-"),
    /** A public name's add (20 minutes). A finished one sets {@link RequestState#name()}. */
    ADD_PUBLIC_NAME(Duration.ofMinutes(20), null, "sandbox-dns-add-"),
    /** A public name's removal (15 minutes). */
    REMOVE_PUBLIC_NAME(Duration.ofMinutes(15), null, "sandbox-dns-remove-"),
    /**
     * A web terminal's open or its close: they share one workflow id per sandbox. A finished one sets
     * {@link RequestState#terminal()} (an open) or {@link RequestState#terminalClosed()} (a close). Its limit is the
     * open's, 30 minutes (a close's is 15).
     */
    TERMINAL(Duration.ofMinutes(30), null, "sandbox-terminal-"),
    /** An extend (10 minutes). A finished one sets {@link RequestState#extended()}. */
    EXTEND(Duration.ofMinutes(10), null, "sandbox-extend-"),
    /**
     * A pause, a suspend or a resume: they share one workflow id per sandbox. A finished one sets
     * {@link RequestState#state()}. Its limit is a suspend's or a resume's, 35 minutes (a pause's is 10).
     */
    STATE_CHANGE(Duration.ofMinutes(35), null, "sandbox-state-"),
    /** A fork (45 minutes). A finished one sets {@link RequestState#sandbox()}: the new copy. */
    FORK(Duration.ofMinutes(45), null, "sandbox-fork-"),
    /** A snapshot's delete (30 minutes). */
    DELETE_SNAPSHOT(Duration.ofMinutes(30), null, "sandbox-snapshot-delete-"),
    /**
     * A snapshot's take (40 minutes): one workflow id per sandbox, "sandbox-snapshot-&lt;sandbox id&gt;". A finished
     * one sets {@link RequestState#snapshot()}.
     */
    TAKE_SNAPSHOT(Duration.ofMinutes(40), Pattern.compile("^sandbox-snapshot-[0-9a-f-]{36}$"), "sandbox-snapshot-"),
    /**
     * A resize (20 minutes): one workflow id per sandbox, "sandbox-resize-&lt;sandbox id&gt;". A finished one sets
     * {@link RequestState#resized()}.
     */
    RESIZE(Duration.ofMinutes(20), null, "sandbox-resize-"),
    /**
     * A change of a sandbox's egress rules (15 minutes): one workflow id per sandbox,
     * "sandbox-egress-rules-&lt;sandbox id&gt;". A finished one sets {@link RequestState#egress()}.
     */
    CHANGE_EGRESS(Duration.ofMinutes(15), null, "sandbox-egress-rules-"),
    /**
     * A change of a sandbox's lifecycle (25 minutes): one at a time per sandbox, "sandbox-lifecycle-&lt;sandbox
     * id&gt;". A finished one sets {@link RequestState#lifecycle()}.
     */
    LIFECYCLE(Duration.ofMinutes(25), null, "sandbox-lifecycle-"),
    /**
     * A change of a sandbox's secrets (55 minutes): one at a time per sandbox, "sandbox-secrets-&lt;sandbox id&gt;".
     * A finished one sets {@link RequestState#secrets()}.
     */
    SECRETS(Duration.ofMinutes(55), null, "sandbox-secrets-"),
    /**
     * A change of a sandbox's SSH keys, "sandbox-ssh-keys-&lt;sandbox id&gt;", or the removal of every key,
     * "sandbox-ssh-revoke-&lt;sandbox id&gt;". A finished one sets {@link RequestState#ssh()}. Its limit is the
     * removal's, 170 minutes (a change's workflow ends by 55 minutes).
     */
    SSH_KEYS(Duration.ofMinutes(170), null, "sandbox-ssh-keys-", "sandbox-ssh-revoke-"),
    /**
     * A template build's start (12 minutes), "sandbox-template-build-&lt;uuid&gt;": the build once redu accepted it,
     * in {@link RequestState#build()} (it then goes on by itself).
     */
    TEMPLATE_BUILD(Duration.ofMinutes(12), Pattern.compile("^sandbox-template-build-[0-9a-f-]{36}$"),
            "sandbox-template-build-"),
    /** A template's delete (10 minutes), "sandbox-template-delete-&lt;template id&gt;-&lt;uuid&gt;". */
    DELETE_TEMPLATE(Duration.ofMinutes(10), Pattern.compile("^sandbox-template-delete-[0-9a-f-]{36}-[0-9a-f-]{36}$"),
            "sandbox-template-delete-");

    private final String[] prefixes;
    /** The whole id's shape, where a prefix alone could name another request (as the API tells them). */
    private final Pattern shape;
    private final Duration limit;

    RequestKind(Duration limit, Pattern shape, String... prefixes) {
        this.prefixes = prefixes;
        this.shape = shape;
        this.limit = limit;
    }

    /** The longest a request of this kind can run. */
    public Duration limit() {
        return limit;
    }

    /** The kind of a workflow id (the shapes the API gives them), or null for an id of another shape. */
    public static RequestKind of(String workflowId) {
        String id = workflowId == null ? "" : workflowId.toLowerCase(Locale.ROOT);
        for (RequestKind k : values()) {
            for (String prefix : k.prefixes) {
                if (id.startsWith(prefix)) {
                    if (k.shape != null && !k.shape.matcher(id).matches()) {
                        return null;
                    }
                    return k;
                }
            }
        }
        return null;
    }
}

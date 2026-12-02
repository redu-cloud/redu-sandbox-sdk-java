package cloud.redu.sandbox;

import java.util.List;

/** Where to read a sandbox's audit log from, how much per request, and which kinds ({@link Sandboxes#auditLog}). */
public final class AuditLogOptions {
    long since;
    int limit;
    List<String> kinds = List.of();

    /** The defaults: from the start of the log, 200 events per request, every kind. */
    public AuditLogOptions() {
    }

    /** Where to start: 0, or the nextSince a read returned. */
    public AuditLogOptions since(long since) {
        this.since = since;
        return this;
    }

    /** At most this many events per request: 1 to 500. 0: redu's default, 200. */
    public AuditLogOptions limit(int limit) {
        this.limit = limit;
        return this;
    }

    /**
     * Only these kinds: each an event kind or a family of kinds ("exec", "exec.request", "file", "file.write",
     * "egress", "proc", "rule", "vm"), up to 10. None: every kind. A page read with kinds leaves the other kinds out,
     * so only each record's own h can be checked ({@link AuditChain#verifyEach}): read without kinds to check the
     * chain.
     */
    public AuditLogOptions kind(String... kinds) {
        for (String k : kinds) {
            if (k == null) {
                throw new IllegalArgumentException("redu: a kind cannot be null");
            }
        }
        this.kinds = List.of(kinds);
        return this;
    }
}

package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * One event of a sandbox's audit log, as redu answered it: a record exactly as the sandbox service wrote it, or a
 * record withheld in its place ({@link #withheld()} set), with its chain fields. Nothing of a record is renamed or
 * left out: {@link #record()} is the whole record, and {@link #text()} its own JSON text, which the chain hashes
 * ({@link AuditChain}).
 *
 * @param seq its place in the log: 1, 2, 3 without gaps
 * @param kind what happened: exec.request, exec.result, exec.kill, file.write, file.read, egress.connect,
 *     egress.close, egress.error, egress.refused, rule.deny, rule.match, proc.exec, proc.exit, sandbox.claim,
 *     vm.paused, vm.resumed, vm.suspended, vm.snapshot, vm.destroyed and others
 * @param source "api", "net", "rule", "engine" or "guest"
 * @param trust "host": written by the host from what it saw (an exec.result's exit code, durations and output are
 *     what the agent inside the sandbox answered); "guest": reported from inside the sandbox, which a program with
 *     root there can stop or forge
 * @param prev the h of the record before (64 zeros for seq 1)
 * @param h its own h
 * @param tNs the host's wall clock, in nanoseconds
 * @param monoNs the host's monotonic clock, in nanoseconds
 * @param sandboxId the sandbox
 * @param data what the record says (never a command's env, its output or a file's content)
 * @param at a withheld record's time (ISO 8601)
 * @param withheld why the record is withheld ("platform_detail", "too_large" or "not_json"), or null for a whole
 *     record
 * @param bytes a withheld record's size, in bytes
 * @param text its own JSON text, exactly as redu answered it
 * @param record the whole record (or the withheld record's fields), every number as written
 */
public record AuditEvent(
        long seq,
        String kind,
        String source,
        String trust,
        String prev,
        String h,
        Long tNs,
        Long monoNs,
        String sandboxId,
        JsonNode data,
        String at,
        String withheld,
        Long bytes,
        String text,
        JsonNode record) {

    /** Whether the record is withheld: its own text is not answered, so its h cannot be checked. */
    public boolean isWithheld() {
        return withheld != null;
    }

    /** An event from its JSON text (an object), as redu answered it. IllegalArgumentException for any other text. */
    public static AuditEvent of(String text) {
        AuditJson.Node n = AuditJson.parse(text);
        if (n.type() != AuditJson.Type.OBJECT) {
            throw new AuditJson.Invalid("an audit event is a JSON object");
        }
        return of(text, n);
    }

    static AuditEvent of(String text, AuditJson.Node n) {
        JsonNode r = Json.tree(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (r == null || !r.isObject()) {
            throw new AuditJson.Invalid("an audit event is a JSON object");
        }
        Long seq = lng(r, "seq");
        return new AuditEvent(seq == null ? 0 : seq,
                str(r, "kind"), str(r, "source"), str(r, "trust"), str(r, "prev"), str(r, "h"), lng(r, "t_ns"),
                lng(r, "mono_ns"), str(r, "sandbox_id"), r.get("data"), str(r, "at"), str(r, "withheld"),
                lng(r, "bytes"), text, r);
    }

    private static String str(JsonNode r, String k) {
        JsonNode v = r.get(k);
        return v != null && v.isTextual() ? v.textValue() : null;
    }

    private static Long lng(JsonNode r, String k) {
        JsonNode v = r.get(k);
        return v != null && v.isIntegralNumber() && v.canConvertToLong() ? v.longValue() : null;
    }

    /** No record's text or data, which can hold command lines: only what places it in the log. */
    @Override
    public String toString() {
        return "AuditEvent[seq=" + seq + ", kind=" + kind + ", source=" + source + ", trust=" + trust + ", prev=" + prev
                + ", h=" + h + (withheld == null ? "" : ", withheld=" + withheld) + "]";
    }
}

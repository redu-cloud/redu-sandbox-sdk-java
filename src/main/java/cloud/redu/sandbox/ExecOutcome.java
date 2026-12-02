package cloud.redu.sandbox;

/** A command's result, with the Idempotency-Key it ran under and how many requests it took. */
public record ExecOutcome(ExecResult result, String idempotencyKey, int attempts) {
    /** The exit code, or null when a signal ended it. */
    public Integer exitCode() {
        return result.exitCode();
    }

    /** The signal that ended it, if one did. */
    public Integer signal() {
        return result.signal();
    }

    /** Its standard output, cut at 64 KiB. */
    public String stdout() {
        return result.stdout();
    }

    /** Its standard error, cut at 64 KiB. */
    public String stderr() {
        return result.stderr();
    }

    /** In milliseconds, with a fraction. */
    public Double durationMs() {
        return result.durationMs();
    }

    /** True when the command resumed the sandbox from suspend before it ran. */
    public boolean resumed() {
        return result.resumed();
    }
}

package cloud.redu.sandbox;

/**
 * Whether a command ran, as far as its answer says. It is set only on errors of {@link Sandboxes#exec} and
 * {@link Sandboxes#startCommand}; it is null on every other error.
 */
public enum Ran {
    /** The command ran (502 exec_result_lost). Check its effects before running it again. */
    YES("yes"),
    /** Nothing ran. Running it again is safe (with a new Idempotency-Key when the key was yours). */
    NO("no"),
    /**
     * It may have run, or may still run. Repeat it only with the same Idempotency-Key, which never runs it twice,
     * or check its effects first.
     */
    UNKNOWN("unknown");

    private final String wire;

    Ran(String wire) {
        this.wire = wire;
    }

    /** The lower-case name the other redu SDKs use: "yes", "no" or "unknown". */
    public String value() {
        return wire;
    }
}

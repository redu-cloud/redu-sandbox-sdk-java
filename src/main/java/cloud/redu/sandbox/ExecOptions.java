package cloud.redu.sandbox;

/** The options of {@link Sandboxes#exec} and {@link Sandboxes#startCommand}. */
public final class ExecOptions {
    /** How many requests one call sends at most when {@link #maxAttempts} is not set. */
    public static final int DEFAULT_ATTEMPTS = 4;

    String idempotencyKey;
    int maxAttempts;

    /** The defaults. */
    public ExecOptions() {
    }

    /**
     * The command's Idempotency-Key. Unset: a new random key per call. redu binds the key to the first command
     * started with it in the account for about a day, and answers a repeat from that command without running it
     * again, which is what lets this client repeat a command whose answer was lost. With a key of your own, a
     * failure that ran nothing (exec_not_started, sandbox_busy) is returned to you, since that key keeps that answer
     * for about a day; with the default key the client tries once more under a new key.
     */
    public ExecOptions idempotencyKey(String key) {
        this.idempotencyKey = key;
        return this;
    }

    /** How many requests one call may send in all (repeats after a lost answer included). 0: 4. */
    public ExecOptions maxAttempts(int n) {
        this.maxAttempts = n;
        return this;
    }
}

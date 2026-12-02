package cloud.redu.sandbox;

import java.time.Duration;

/** The options of {@link Sandboxes#extend}. */
public final class ExtendOptions {
    String idempotencyKey;
    Duration waitTimeout;

    /** The defaults. */
    public ExtendOptions() {
    }

    /**
     * Sent as Idempotency-Key. Leave it unset for a keep-alive: redu replays the first answer to a repeated key for
     * 24 hours, so an extend repeated under one key extends nothing. Extending again without a key is always safe:
     * it never shortens the sandbox's life.
     */
    public ExtendOptions idempotencyKey(String key) {
        this.idempotencyKey = key;
        return this;
    }

    /** How long to wait for a 202's request to end. Unset or zero: the longest an extend can run (10 minutes). */
    public ExtendOptions waitTimeout(Duration d) {
        this.waitTimeout = d;
        return this;
    }
}

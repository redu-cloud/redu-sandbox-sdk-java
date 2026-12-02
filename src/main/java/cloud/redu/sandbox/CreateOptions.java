package cloud.redu.sandbox;

import java.time.Duration;

/**
 * The options of {@link Sandboxes#create}, {@link Sandboxes#addPublicName}, {@link Sandboxes#takeSnapshot} and
 * {@link Sandboxes#fork}.
 */
public final class CreateOptions {
    String idempotencyKey;
    Duration waitTimeout;

    /** The defaults. */
    public CreateOptions() {
    }

    /**
     * Sent as Idempotency-Key. redu stores the first 2xx answer (201, or its 202 with the workflow id) under the key
     * and the credential for 24 hours, so repeating the call with the same key AFTER it answered gets that answer
     * again instead of a second sandbox (or name, snapshot or copy). A repeat while the first is still waiting for its
     * answer is not covered. This client never repeats a create, a take or a fork by itself.
     */
    public CreateOptions idempotencyKey(String key) {
        this.idempotencyKey = key;
        return this;
    }

    /** How long to wait for a 202's request to end. Unset or zero: the longest the request can run. */
    public CreateOptions waitTimeout(Duration d) {
        this.waitTimeout = d;
        return this;
    }
}

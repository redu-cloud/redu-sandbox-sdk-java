package cloud.redu.sandbox;

/**
 * What a start method returns: the value when redu answered at once, or the 202's {@link PendingRequest} (read it
 * with {@link Sandboxes#getRequest} or {@link Sandboxes#waitForRequest}). A delete or a name's removal that is done
 * has neither: its value is null and it is done.
 *
 * @param <T> the value's type
 */
public record Started<T>(T value, PendingRequest pending) {
    /** Whether redu answered at once (no 202). */
    public boolean isDone() {
        return pending == null;
    }

    static <T> Started<T> done(T value) {
        return new Started<>(value, null);
    }

    static <T> Started<T> waiting(PendingRequest p) {
        return new Started<>(null, p);
    }
}

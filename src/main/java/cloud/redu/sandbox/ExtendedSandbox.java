package cloud.redu.sandbox;

/**
 * The answer of {@link Sandboxes#extend}: the sandbox with its new expiresAt, null when it has no end.
 *
 * @param sandbox the sandbox, with its new expiresAt and its maxExpiresAt
 * @param previousExpiresAt when it would have ended before this extend; null when it already had no end
 * @param capped true when a longest life cut the ask (the platform's, or 30 days from its create for an account with
 *     no card and for the free sandbox): it cannot live past that
 * @param extended false when it already lived longer than asked, or already had no end, so its end did not change
 */
public record ExtendedSandbox(Sandbox sandbox, String previousExpiresAt, boolean capped, boolean extended) {
    /** The sandbox's id. */
    public String id() {
        return sandbox.id();
    }

    /** When it now ends; null: it has no end. */
    public String expiresAt() {
        return sandbox.expiresAt();
    }

    /** The latest it can live; null: there is none (no end, or no longest life). */
    public String maxExpiresAt() {
        return sandbox.maxExpiresAt();
    }
}

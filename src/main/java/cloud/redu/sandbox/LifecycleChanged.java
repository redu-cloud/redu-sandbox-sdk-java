package cloud.redu.sandbox;

/**
 * The answer of {@link Sandboxes#setLifecycle}: the lifecycle after the change, and what the change did.
 *
 * @param lifecycle the lifecycle after the change
 * @param changed what it changed: each part only when it changed it
 * @param asRecorded true when the change was made but the read of the sandbox just after it failed, so this view is
 *     the platform's record ({@link Sandboxes#getLifecycle} again for the live one)
 */
public record LifecycleChanged(SandboxLifecycle lifecycle, LifecycleChanges changed, boolean asRecorded) {
}

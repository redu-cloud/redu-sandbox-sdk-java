package cloud.redu.sandbox;

/**
 * The answer of {@link Sandboxes#resize}: the sandbox at its new size, its size before and after, and what an hour of
 * it costs at that size. It is billed at its new size from then on.
 *
 * @param sandbox the sandbox at its new size ({@link Sandbox#vcpus()}, {@link Sandbox#memoryMb()})
 * @param from its size before the resize
 * @param to its size after the resize
 * @param price what it costs at its new size; null from an answer without it
 */
public record ResizedSandbox(Sandbox sandbox, SandboxSize from, SandboxSize to, SandboxPrice price) {
    /** The sandbox's id. */
    public String id() {
        return sandbox.id();
    }

    /** Its vCPUs now. */
    public Integer vcpus() {
        return sandbox.vcpus();
    }

    /** Its memory now, in MB. */
    public Integer memoryMb() {
        return sandbox.memoryMb();
    }
}

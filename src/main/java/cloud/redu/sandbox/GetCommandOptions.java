package cloud.redu.sandbox;

/** The options of {@link Sandboxes#getCommand}. */
public final class GetCommandOptions {
    long stdoutOffset;
    long stderrOffset;
    int waitMs;

    /** The defaults: from the start of each stream, no wait. */
    public GetCommandOptions() {
    }

    /** The bytes of stdout already read: the answer holds what follows. Give the last answer's stdoutNext. */
    public GetCommandOptions stdoutOffset(long n) {
        this.stdoutOffset = n;
        return this;
    }

    /** The bytes of stderr already read. Give the last answer's stderrNext. */
    public GetCommandOptions stderrOffset(long n) {
        this.stderrOffset = n;
        return this;
    }

    /** 0 to 20000: how long redu waits for output past the offsets, or the command's end. Default 0. */
    public GetCommandOptions waitMs(int ms) {
        this.waitMs = ms;
        return this;
    }
}

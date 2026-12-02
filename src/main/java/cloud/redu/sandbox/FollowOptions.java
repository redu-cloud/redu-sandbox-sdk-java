package cloud.redu.sandbox;

import java.time.Duration;

/** The options of {@link Sandboxes#followCommand} and {@link Sandboxes#waitForCommand}. */
public final class FollowOptions {
    long stdoutOffset;
    long stderrOffset;
    int waitMs;
    Duration timeout;

    /** The defaults: from the start, each read waiting 20 s, until the command ends. */
    public FollowOptions() {
    }

    /** Where to start reading stdout. */
    public FollowOptions stdoutOffset(long n) {
        this.stdoutOffset = n;
        return this;
    }

    /** Where to start reading stderr. */
    public FollowOptions stderrOffset(long n) {
        this.stderrOffset = n;
        return this;
    }

    /** How long each read waits for output: 1 to 20000. 0: 20000. */
    public FollowOptions waitMs(int ms) {
        this.waitMs = ms;
        return this;
    }

    /**
     * Stops following with {@link ReduException#WAIT_TIMEOUT} while the command runs on. Unset or zero: until it
     * ends. Each read waits at most the time left of it.
     */
    public FollowOptions timeout(Duration d) {
        this.timeout = d;
        return this;
    }
}

package cloud.redu.sandbox;

import java.time.Duration;

/** How a request that redu has not finished within its wait (about 40 s, a 202) is waited on. */
public final class WaitOptions {
    Duration waitTimeout;

    /** The defaults. */
    public WaitOptions() {
    }

    /** How long to wait for a 202's request to end. Unset or zero: the longest the request can run. */
    public WaitOptions waitTimeout(Duration d) {
        this.waitTimeout = d;
        return this;
    }

    static Duration of(WaitOptions o) {
        return o == null ? null : o.waitTimeout;
    }
}

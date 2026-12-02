package cloud.redu.sandbox;

/** The options of {@link Sandboxes#readEgressLog}. */
public final class EgressLogOptions {
    long since;
    int limit;

    /** The defaults: from the start of the log, 200 events per request. */
    public EgressLogOptions() {
    }

    /** Where to start: 0, or the nextSince a read returned. */
    public EgressLogOptions since(long since) {
        this.since = since;
        return this;
    }

    /** At most this many events per request: 1 to 500. 0: redu's default, 200. */
    public EgressLogOptions limit(int limit) {
        this.limit = limit;
        return this;
    }
}

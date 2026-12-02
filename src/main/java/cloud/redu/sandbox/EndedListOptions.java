package cloud.redu.sandbox;

/** The options of {@link Sandboxes#listEnded}: one page's size, and where it starts. */
public final class EndedListOptions {
    int limit;
    String cursor;

    /** The first page, with redu's default size (50). */
    public EndedListOptions() {
    }

    /** At most this many per page: 1 to {@link Sandboxes#ENDED_PAGE_MAX_LIMIT} (100); 0 for redu's default, 50. */
    public EndedListOptions limit(int limit) {
        this.limit = limit;
        return this;
    }

    /** The last page's {@link EndedSandboxPage#nextCursor()}; null for the first page. */
    public EndedListOptions cursor(String cursor) {
        this.cursor = cursor;
        return this;
    }
}

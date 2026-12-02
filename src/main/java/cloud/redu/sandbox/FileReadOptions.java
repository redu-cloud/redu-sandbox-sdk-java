package cloud.redu.sandbox;

/** The options of {@link Sandboxes#readFileRanges} and {@link Sandboxes#readLargeFile}. */
public final class FileReadOptions {
    long offset;
    long chunkBytes;

    /** The defaults: from the start, 8 MiB per request. */
    public FileReadOptions() {
    }

    /** Where to start. Default 0. */
    public FileReadOptions offset(long n) {
        this.offset = n;
        return this;
    }

    /** How many bytes to ask for in each part. 0, or more than 8 MiB: 8 MiB. */
    public FileReadOptions chunkBytes(long n) {
        this.chunkBytes = n;
        return this;
    }
}

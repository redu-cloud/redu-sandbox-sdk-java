package cloud.redu.sandbox;

/** The options of {@link Sandboxes#writeFile}. */
public final class WriteFileOptions {
    String mode;

    /** The defaults: the sandbox's own permission bits. */
    public WriteFileOptions() {
    }

    /** Its permission bits, 3 or 4 octal digits ("644", "0755"). */
    public WriteFileOptions mode(String mode) {
        this.mode = mode;
        return this;
    }
}

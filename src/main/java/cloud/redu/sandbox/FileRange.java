package cloud.redu.sandbox;

/**
 * A part of a file read from a sandbox: data (at most 8 MiB) starting at offset. next is where the next part
 * starts. size is the file's size, or -1 while the sandbox does not know it (a file that is still growing, a /proc
 * file).
 */
public record FileRange(byte[] data, long offset, long next, long size) {
    @Override
    public String toString() {
        return "FileRange[bytes=" + data.length + ", offset=" + offset + ", next=" + next + ", size=" + size + "]";
    }
}

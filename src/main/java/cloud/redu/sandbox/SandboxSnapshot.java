package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A snapshot of a sandbox: its files, memory and running programs at one moment. It is kept until it is deleted, also
 * after its sandbox is gone, on the server the sandbox ran on: it is not a backup. A sandbox created from it
 * ({@link CreateSandboxInput#fromSnapshot}) starts as the sandbox was, at its size.
 *
 * @param name the name given at the take, or null
 * @param sandboxId the sandbox it was taken of
 * @param template the sandbox's template: a sandbox created from it is recorded with this one
 * @param status {@link #CREATING}, {@link #AVAILABLE}, {@link #DELETING} or {@link #ERROR}
 * @param sizeBytes what it holds on its server (its memory, and the blocks of its disk it used), once known
 * @param price what it costs to keep; null from an API before snapshots were priced
 */
public record SandboxSnapshot(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("sandbox_id") String sandboxId,
        @JsonProperty("template") String template,
        @JsonProperty("status") String status,
        @JsonProperty("vcpus") Integer vcpus,
        @JsonProperty("memory_mb") Integer memoryMb,
        @JsonProperty("disk_gb") Integer diskGb,
        @JsonProperty("size_bytes") Long sizeBytes,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("price") SnapshotPrice price) {

    /** It is still being taken. */
    public static final String CREATING = "creating";
    /** It is taken: sandboxes can be created from it. */
    public static final String AVAILABLE = "available";
    /** It is being deleted. */
    public static final String DELETING = "deleting";
    /** The take failed. */
    public static final String ERROR = "error";

    /** Whether sandboxes can be created from it now. */
    public boolean isAvailable() {
        return AVAILABLE.equals(status);
    }
}

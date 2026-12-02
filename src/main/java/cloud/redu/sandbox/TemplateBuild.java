package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A template build as redu answers it ({@link Sandboxes#buildTemplate}, {@link Sandboxes#getTemplateBuild}). A build
 * is accepted ({@link #QUEUED}) and then goes on by itself, through pulling, unpacking, building, uploading and
 * registering, to {@link #DONE} (with its templateId) or {@link #FAILED} (with its error).
 *
 * @param status one of the constants below, or a value redu adds later
 * @param templateId the template it made, once it is done: create a sandbox with
 *     {@code CreateSandboxInput.of(templateId)}
 * @param error why it failed, when it did
 * @param sizeBytes the size of the template it made: what it is billed for while it is kept
 * @param cancelRequested true once a cancel was asked
 * @param price what a month of keeping its template costs: a built template is billed as a snapshot is, until it is
 *     deleted
 * @param log its log, on {@link Sandboxes#getTemplateBuild} only (null otherwise)
 */
public record TemplateBuild(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("image") String image,
        @JsonProperty("status") String status,
        @JsonProperty("template_id") String templateId,
        @JsonProperty("digest") String digest,
        @JsonProperty("error") String error,
        @JsonProperty("size_bytes") Long sizeBytes,
        @JsonProperty("vcpus") Integer vcpus,
        @JsonProperty("memory_mb") Integer memoryMb,
        @JsonProperty("disk_gb") Integer diskGb,
        @JsonProperty("cancel_requested") boolean cancelRequested,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("started_at") String startedAt,
        @JsonProperty("finished_at") String finishedAt,
        @JsonProperty("price") SnapshotPrice price,
        @JsonProperty("log") String log) {

    public static final String QUEUED = "queued";
    public static final String PULLING = "pulling";
    public static final String UNPACKING = "unpacking";
    public static final String BUILDING = "building";
    public static final String UPLOADING = "uploading";
    /** Registering its template: a cancel no longer stops it. */
    public static final String REGISTERING = "registering";
    /** Done: its template is templateId. */
    public static final String DONE = "done";
    /** Failed (or cancelled): error says why. */
    public static final String FAILED = "failed";

    /** Whether it has ended: done or failed. */
    public boolean isEnded() {
        return DONE.equals(status) || FAILED.equals(status);
    }
}

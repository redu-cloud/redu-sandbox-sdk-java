package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What {@link Sandboxes#cancelTemplateBuild} did.
 *
 * @param status {@link #FORGOTTEN}, {@link #CANCELLING}, {@link #FINISHING} or {@link #PENDING}
 * @param message redu's sentence, when it gave one
 * @param hint redu's hint, when it gave one
 * @param workflowId on {@link #PENDING}: the request's id. It is not read at /v1/sandboxes/requests: cancel again
 *     instead
 */
public record TemplateBuildCancel(
        @JsonProperty("id") String id,
        @JsonProperty("status") String status,
        @JsonProperty("message") String message,
        @JsonProperty("hint") String hint,
        @JsonProperty("workflow_id") String workflowId) {

    /** A build that had ended is no longer listed; the template it made stays, billed until it is deleted. */
    public static final String FORGOTTEN = "forgotten";
    /** A running build stops at its next step, cleans up and then reads failed: cancel it again to forget it. */
    public static final String CANCELLING = "cancelling";
    /** Too late to stop: it is registering its template, which is then billed until it is deleted. */
    public static final String FINISHING = "finishing";
    /** redu had no answer within its wait: cancel it again in a moment. */
    public static final String PENDING = "pending";
}

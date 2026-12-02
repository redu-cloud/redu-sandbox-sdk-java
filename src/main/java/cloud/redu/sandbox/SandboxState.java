package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The answer of {@link Sandboxes#pause}, {@link Sandboxes#suspend} and {@link Sandboxes#resume}.
 *
 * <p>"paused": its CPUs stop and it keeps its memory (billed for that memory, never for CPU; it runs no commands).
 * "suspended": its memory and disk are saved and its memory freed (no memory charge; its next command or a resume
 * brings it back). "running": it runs again. Paused or suspended, it is still deleted at expiresAt (null: no end) and
 * still counts against the account's limits.
 *
 * @param action "pause", "suspend" or "resume"
 * @param status "running", "paused" or "suspended"
 * @param already true when it was in that state already: nothing changed
 * @param from "disk" for a resume of a suspended sandbox, else null
 * @param expiresAt when it is deleted by itself; null for a sandbox with no end
 */
public record SandboxState(
        @JsonProperty("id") String id,
        @JsonProperty("action") String action,
        @JsonProperty("status") String status,
        @JsonProperty("already") boolean already,
        @JsonProperty("from") String from,
        @JsonProperty("expires_at") String expiresAt) {
}

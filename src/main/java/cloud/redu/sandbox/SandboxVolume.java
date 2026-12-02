package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A volume attached to a sandbox, as every read of it shows it ({@link Sandbox#volumes()}).
 *
 * @param mountPath where it is mounted in the sandbox; null when the sandbox service does not say
 * @param status "attaching", "attached", "detaching" or "error"
 */
public record SandboxVolume(
        @JsonProperty("volume_id") String volumeId,
        @JsonProperty("mount_path") String mountPath,
        @JsonProperty("status") String status) {
}

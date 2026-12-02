package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A sandbox's vCPUs and memory: what a resize changes.
 *
 * @param vcpus its vCPUs
 * @param memoryMb its memory, in MB
 */
public record SandboxSize(@JsonProperty("vcpus") Integer vcpus, @JsonProperty("memory_mb") Integer memoryMb) {
}

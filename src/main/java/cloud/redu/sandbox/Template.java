package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A template a sandbox can be made from, with the size every sandbox made from it gets.
 *
 * @param price what a sandbox of this size costs; null before the redu API version that adds sandbox billing
 */
public record Template(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("vcpus") Integer vcpus,
        @JsonProperty("memory_mb") Integer memoryMb,
        @JsonProperty("disk_gb") Integer diskGb,
        @JsonProperty("price") SandboxPrice price) {
}

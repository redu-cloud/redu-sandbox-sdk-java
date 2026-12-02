package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * The sizes a resize of one sandbox may ask ({@link Sandbox#resizeRange()}), as the sandbox service reports them: vCPUs
 * from minVcpus to maxVcpus, memory from minMemoryMb to maxMemoryMb in steps of memoryStepMb from minMemoryMb. Set by
 * the size it was created at, and fixed while it lives.
 */
public record SandboxResizeRange(int minVcpus, int maxVcpus, int minMemoryMb, int maxMemoryMb, int memoryStepMb) {

    /** The range redu answered, or null unless every field is a whole number (redu sends it whole, or not at all). */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static SandboxResizeRange fromJson(JsonNode n) {
        if (n == null || !n.isObject()) {
            return null;
        }
        int[] v = new int[5];
        String[] keys = {"min_vcpus", "max_vcpus", "min_memory_mb", "max_memory_mb", "memory_step_mb"};
        for (int i = 0; i < keys.length; i++) {
            JsonNode x = n.get(keys[i]);
            if (x == null || !x.isIntegralNumber() || !x.canConvertToInt() || x.intValue() < 1) {
                return null;
            }
            v[i] = x.intValue();
        }
        return new SandboxResizeRange(v[0], v[1], v[2], v[3], v[4]);
    }

    /** Whether a resize to vcpus and memoryMb (either null: not asked) is inside this range. */
    public boolean allows(Integer vcpus, Integer memoryMb) {
        boolean okV = vcpus == null || (vcpus >= minVcpus && vcpus <= maxVcpus);
        boolean okM = memoryMb == null || (memoryMb >= minMemoryMb && memoryMb <= maxMemoryMb
                && (memoryMb - minMemoryMb) % memoryStepMb == 0);
        return okV && okM;
    }
}

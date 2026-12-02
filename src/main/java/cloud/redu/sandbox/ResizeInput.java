package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The size a running sandbox should have ({@link Sandboxes#resize}): its vCPUs, its memory, or both. A target, not a
 * step, so asking again for the same size is safe.
 */
public final class ResizeInput {
    private Integer vcpus;
    private Integer memoryMb;

    /** Nothing set yet: set vcpus, memoryMb or both. */
    public ResizeInput() {
    }

    /** 1 to 4. */
    public ResizeInput vcpus(int vcpus) {
        this.vcpus = vcpus;
        return this;
    }

    /**
     * 1024 to 8192, within the range the sandbox's template allows: memory moves in 2 MB steps, and a shrink stops at
     * what the sandbox can free.
     */
    public ResizeInput memoryMb(int memoryMb) {
        this.memoryMb = memoryMb;
        return this;
    }

    ObjectNode toJson() {
        if (vcpus == null && memoryMb == null) {
            throw new IllegalArgumentException("redu: a resize needs vcpus, memoryMb or both");
        }
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (vcpus != null) {
            o.put("vcpus", vcpus);
        }
        if (memoryMb != null) {
            o.put("memory_mb", memoryMb);
        }
        return o;
    }
}

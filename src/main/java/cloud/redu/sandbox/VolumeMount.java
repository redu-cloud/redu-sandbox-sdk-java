package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A volume of yours to attach and mount at a create ({@link CreateSandboxInput#volumes}). The client checks only that
 * the id is given; what a mount path may be (absolute; not in /proc, /sys, /dev, /run, /etc, /usr, /bin, /sbin, /lib,
 * /lib64, /boot, /var, /tmp or /; no two at the same place or one inside the other) is redu's to check: 400
 * validation_error, with the field's path in the error's details.
 *
 * <pre>{@code
 * VolumeMount.of(volumeId).mountPath("/work")
 * }</pre>
 */
public final class VolumeMount {
    private final String id;
    private String mountPath;
    private Boolean format;

    private VolumeMount(String id) {
        this.id = id;
    }

    /** A volume's id (GET /v1/volumes/list), mounted at redu's default, /mnt/volumes/&lt;id&gt;. */
    public static VolumeMount of(String id) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("redu: a volume to attach needs its id (GET /v1/volumes/list)");
        }
        return new VolumeMount(id);
    }

    /** Where it is mounted in the sandbox: an absolute path. Unset: /mnt/volumes/&lt;id&gt;. */
    public VolumeMount mountPath(String mountPath) {
        this.mountPath = mountPath;
        return this;
    }

    /**
     * Unset or true: a volume on which no filesystem, partition table or other signature is found is formatted (so a
     * blank one, and one written raw, loses its data). False: such a volume fails the create instead. A volume with a
     * signature is mounted as it is.
     */
    public VolumeMount format(boolean format) {
        this.format = format;
        return this;
    }

    /** The volume's id. */
    public String id() {
        return id;
    }

    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode().put("id", id);
        if (mountPath != null) {
            o.put("mount_path", mountPath);
        }
        if (format != null) {
            o.put("format", format);
        }
        return o;
    }
}

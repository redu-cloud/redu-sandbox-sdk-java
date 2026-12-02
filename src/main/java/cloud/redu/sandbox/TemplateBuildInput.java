package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Objects;

/**
 * The body of POST /v1/sandboxes/templates/builds ({@link Sandboxes#buildTemplate}): a private template built from a
 * container image. The schema is strict: a field left unset is left out of the body, and redu checks the bounds.
 * {@link #toString()} never shows the registry credentials.
 *
 * <pre>{@code
 * TemplateBuildInput.of("my-python", "python:3.12").memoryMb(2048)
 * TemplateBuildInput.of("app", "ghcr.io/acme/app:1.0").registryAuth("acme", token)
 * }</pre>
 */
public final class TemplateBuildInput {
    private final String name;
    private final String image;
    private Integer vcpus;
    private Integer memoryMb;
    private Integer diskGb;
    private String registryUsername;
    private String registryPassword;

    private TemplateBuildInput(String name, String image) {
        this.name = name;
        this.image = image;
    }

    /**
     * A build of this image under this name. name: 1 to 100 letters, digits, '.', '_' and '-', starting with a letter
     * or a digit, once per account. image: [registry/]repository[:tag][@sha256:digest], Docker Hub when no registry is
     * named, such as python:3.12 or ghcr.io/owner/app:1.0; never credentials in it (they go in
     * {@link #registryAuth}).
     */
    public static TemplateBuildInput of(String name, String image) {
        return new TemplateBuildInput(Objects.requireNonNull(name, "name"), Objects.requireNonNull(image, "image"));
    }

    /** Its sandboxes' default vCPUs: 1 to 4. */
    public TemplateBuildInput vcpus(int vcpus) {
        this.vcpus = vcpus;
        return this;
    }

    /** Its sandboxes' default memory: one of {@link Sandboxes#SANDBOX_MEMORY_MB} (1024 when unset). */
    public TemplateBuildInput memoryMb(int memoryMb) {
        this.memoryMb = memoryMb;
        return this;
    }

    /** Its sandboxes' default disk: 1 to 10 GB; it must hold what the image unpacks to. */
    public TemplateBuildInput diskGb(int diskGb) {
        this.diskGb = diskGb;
        return this;
    }

    /**
     * For a private image only: its registry's username and password (or an access token where the registry takes
     * one), 1 to 4096 characters each. Used for this one build only and kept nowhere (redu's own API notes), never
     * answered by redu, and never shown by this client.
     */
    public TemplateBuildInput registryAuth(String username, String password) {
        if (username == null || password == null) {
            throw new IllegalArgumentException("redu: registryAuth needs a username and a password");
        }
        this.registryUsername = username;
        this.registryPassword = password;
        return this;
    }

    /** The template's name. */
    public String name() {
        return name;
    }

    /** The container image. */
    public String image() {
        return image;
    }

    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.put("name", name);
        o.put("image", image);
        if (vcpus != null) {
            o.put("vcpus", vcpus);
        }
        if (memoryMb != null) {
            o.put("memory_mb", memoryMb);
        }
        if (diskGb != null) {
            o.put("disk_gb", diskGb);
        }
        if (registryUsername != null) {
            o.putObject("registry_auth").put("username", registryUsername).put("password", registryPassword);
        }
        return o;
    }

    @Override
    public String toString() {
        return "TemplateBuildInput[name=" + name + ", image=" + image + ", vcpus=" + vcpus + ", memoryMb=" + memoryMb
                + ", diskGb=" + diskGb + ", registryAuth=" + (registryUsername == null ? "null" : "<redacted>") + "]";
    }
}

package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * A sandbox's SSH ({@link Sandboxes#getSsh}, and the answer of a change of its keys): its SSH server, its authorized
 * keys, its host keys and how to connect through the platform. All of it is public data.
 *
 * @param server {@link #RUNNING} or {@link #STOPPED}
 * @param keys its authorized keys
 * @param hostKeys its host keys
 * @param knownHosts the known_hosts lines that pin its host keys, naming the sandbox's id: add them to
 *     ~/.ssh/known_hosts
 * @param connect how to connect: an ssh_config block and the ssh command
 */
public record SandboxSsh(
        @JsonProperty("id") String id,
        @JsonProperty("server") String server,
        @JsonProperty("keys") List<Key> keys,
        @JsonProperty("host_keys") List<HostKey> hostKeys,
        @JsonProperty("known_hosts") List<String> knownHosts,
        @JsonProperty("connect") Connect connect) {

    /** Its SSH server runs (it has a key). */
    public static final String RUNNING = "running";
    /** Its SSH server is stopped (it has no key). */
    public static final String STOPPED = "stopped";

    public SandboxSsh {
        keys = keys == null ? List.of() : List.copyOf(keys);
        hostKeys = hostKeys == null ? List.of() : List.copyOf(hostKeys);
        knownHosts = knownHosts == null ? List.of() : List.copyOf(knownHosts);
    }

    /**
     * One authorized key.
     *
     * @param fingerprint its SHA256 fingerprint, as ssh-keygen -lf prints it: {@link Sandboxes#removeSshKey} takes it
     */
    public record Key(
            @JsonProperty("type") String type,
            @JsonProperty("fingerprint") String fingerprint,
            @JsonProperty("comment") String comment) {
    }

    /** One host key of the sandbox's SSH server. */
    public record HostKey(
            @JsonProperty("type") String type,
            @JsonProperty("fingerprint") String fingerprint,
            @JsonProperty("key") String key) {
    }

    /**
     * How to connect to the sandbox over SSH through the platform.
     *
     * @param user "root"
     * @param ssh the ssh command, with sshConfig's block in ~/.ssh/config
     * @param sshConfig an ssh_config block whose ProxyCommand opens a new session for each connection
     */
    public record Connect(
            @JsonProperty("user") String user,
            @JsonProperty("host_key_alias") String hostKeyAlias,
            @JsonProperty("ssh") String ssh,
            @JsonProperty("ssh_config") String sshConfig,
            @JsonProperty("note") String note) {
    }
}

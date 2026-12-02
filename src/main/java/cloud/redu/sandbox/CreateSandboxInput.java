package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The body of POST /v1/sandboxes: a create from a template ({@link #of}) or from a snapshot of yours
 * ({@link #fromSnapshot}), never both. The schema is strict: a field the API does not know is refused with 400
 * validation_error. A field left unset is left out of the body. The limits below are the server's: it checks them,
 * this client does not repeat the checks (a lifetime included: it caps none).
 *
 * <pre>{@code
 * CreateSandboxInput.of("ubuntu-node").name("build-42").timeoutS(3600).isPublic(true)
 * CreateSandboxInput.fromSnapshot(snapshot.id()).name("from-snapshot")
 * }</pre>
 */
public final class CreateSandboxInput {
    private final String template;
    private final String snapshot;
    private String name;
    private Integer timeoutS;
    private Map<String, String> env;
    private boolean isPublic;
    private Double maxSpend;
    private EgressPolicy egress;
    private Integer vcpus;
    private Integer memoryMb;
    private Integer diskGb;
    private String networkId;
    private List<VolumeMount> volumes;
    private Integer idlePauseS;
    private List<SecretInput> secrets;
    private Boolean free;

    private CreateSandboxInput(String template, String snapshot) {
        this.template = template;
        this.snapshot = snapshot;
    }

    /** A create from this template: a template's name or id from {@link Sandboxes#templates}. */
    public static CreateSandboxInput of(String template) {
        return new CreateSandboxInput(Objects.requireNonNull(template, "template"), null);
    }

    /**
     * A create from a snapshot of yours ({@link SandboxSnapshot#id()}, an available one): the sandbox starts with its
     * files, memory and running programs, at its size, on the server that keeps it, and is recorded with its
     * template. 404 snapshot_not_found, 409 snapshot_unavailable, 503 snapshot_server_unavailable. Needs the redu API
     * version that adds snapshots: an API without it refuses the field.
     */
    public static CreateSandboxInput fromSnapshot(String snapshotId) {
        return new CreateSandboxInput(null, Objects.requireNonNull(snapshotId, "snapshotId"));
    }

    /** 1 to 255 printable characters. */
    public CreateSandboxInput name(String name) {
        this.name = name;
        return this;
    }

    /**
     * How long it lives before it is deleted by itself, in seconds: 60 or more, up to the account's longest life
     * ({@link SandboxLimits#maxLifetimeS()}: 2592000, 30 days, for an account with no card; at most 31536000, 365
     * days), 3600 when left out; {@link Sandboxes#extend} keeps it longer. redu refuses more than the account may have
     * (400 validation_error on timeout_s); this client caps nothing. An API from before extend takes at most 86400.
     *
     * <p>{@link Sandboxes#NO_END} (0) asks for a sandbox with NO END: it runs until it is deleted, or until its
     * maxSpend, its API key's monthly cap or a suspended account ends it, and every read shows its expiresAt and
     * maxExpiresAt as null. It is billed by use as any sandbox. Only where {@link SandboxLimits#noEnd()} is true (the
     * platform offers it and the account has a card: 403 no_end_needs_card otherwise), never with volumes (400
     * validation_error on timeout_s), and never for the free sandbox (403 free_sandbox_options). 503
     * no_end_unavailable when no end cannot be given right now: no sandbox was kept. No end needs the API version of
     * 1 Dec 2026.
     */
    public CreateSandboxInput timeoutS(int seconds) {
        this.timeoutS = seconds;
        return this;
    }

    /** Up to 64 variables, 32 KiB in all; names are letters, digits and _, not starting with a digit. */
    public CreateSandboxInput env(Map<String, String> env) {
        this.env = env == null ? null : new LinkedHashMap<>(env);
        return this;
    }

    /** Puts it on the account's own network, so that it can have public names and a web terminal. */
    public CreateSandboxInput isPublic(boolean isPublic) {
        this.isPublic = isPublic;
        return this;
    }

    /**
     * A spend cap for this sandbox in GBP (at least 0.10, at most 1000): when what it has cost reaches it, the
     * sandbox is deleted, and nothing is charged above it. It can keep running past the cap for up to one usage
     * interval of the sandbox service plus a minute before it is deleted; that run is not charged. Needs the redu
     * API version that adds spend caps: an API without it refuses the field.
     */
    public CreateSandboxInput maxSpend(double gbp) {
        this.maxSpend = gbp;
        return this;
    }

    /**
     * What the sandbox may connect out to ({@link EgressPolicy}). Left unset, everything is allowed. Needs the redu
     * API version that adds egress rules: an API without it refuses the field.
     */
    public CreateSandboxInput egress(EgressPolicy egress) {
        this.egress = egress;
        return this;
    }

    /**
     * Its vCPUs: 1 to 4. Unset: the template's own. A size is for a create from a template only (a sandbox made from
     * a snapshot has the snapshot's size). 400 size_unsupported when the template cannot be made at that size. Every
     * read shows the sandbox's size.
     */
    public CreateSandboxInput vcpus(int vcpus) {
        this.vcpus = vcpus;
        return this;
    }

    /** Its memory: one of {@link Sandboxes#SANDBOX_MEMORY_MB} (1024, 2048, 4096, 8192 MB). Unset: the template's own. */
    public CreateSandboxInput memoryMb(int memoryMb) {
        this.memoryMb = memoryMb;
        return this;
    }

    /** Its disk: 1 to 10 GB, at least that much (a template with more keeps its own). Unset: the template's own. */
    public CreateSandboxInput diskGb(int diskGb) {
        this.diskGb = diskGb;
        return this;
    }

    /**
     * One of your private networks (GET /v1/private_networks): the sandbox reaches your machines there (their own
     * security groups decide what it may reach), all its traffic leaves through that network, and it is not public
     * (not with {@link #isPublic}). 404 network_not_found, 409 network_unusable (no IPv4 subnet).
     */
    public CreateSandboxInput networkId(String networkId) {
        this.networkId = networkId;
        return this;
    }

    /**
     * Up to {@link Sandboxes#VOLUMES_MAX} (2) volumes of yours to attach and mount, from a template only. When the
     * sandbox is deleted or ends they are unmounted and detached and keep their data. An API key needs volume:attach
     * (or volume:*) beside its sandbox scope. 404 volume_not_found, 409 volume_in_use, volume_not_available,
     * volumes_unavailable, 400 volume_unsupported, too_many_volumes, 502 volume_attach_failed (no sandbox was made).
     * Every read shows them ({@link Sandbox#volumes()}); a sandbox with volumes is not snapshotted, forked or suspended
     * (409 sandbox_has_volumes).
     */
    public CreateSandboxInput volumes(VolumeMount... volumes) {
        return volumes(volumes == null ? null : Arrays.asList(volumes));
    }

    /** {@link #volumes(VolumeMount...)} from a list. */
    public CreateSandboxInput volumes(List<VolumeMount> volumes) {
        if (volumes != null && volumes.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("redu: a volume to attach cannot be null");
        }
        this.volumes = volumes == null ? null : List.copyOf(volumes);
        return this;
    }

    /**
     * Seconds without activity (no command, file transfer or connection) before the sandbox is paused by itself: 0 to
     * 86400; 0 never pauses it. A paused sandbox is billed for its memory only, and resumes on its next command.
     * {@link Sandboxes#setLifecycle} changes it later.
     */
    public CreateSandboxInput idlePauseS(int seconds) {
        this.idlePauseS = seconds;
        return this;
    }

    /**
     * Secrets bound to hosts: 1 to 16, each an env variable name, a value and the hosts it may be sent to
     * ({@link SecretInput}). The sandbox sees a placeholder in that variable, and the platform puts the real value
     * into requests to those hosts only, so code in the sandbox never reads it. A value is never shown back, and never
     * shown by this client. It lives in the sandbox's own memory; to keep the sandbox through the platform's maintenance
     * it is written into the sandbox's saved state on the server it runs on, readable by the platform only, and removed
     * when the sandbox is brought back. A name may not also be in {@link #env}.
     */
    public CreateSandboxInput secrets(SecretInput... secrets) {
        return secrets(secrets == null ? null : Arrays.asList(secrets));
    }

    /** {@link #secrets(SecretInput...)} from a list. */
    public CreateSandboxInput secrets(List<SecretInput> secrets) {
        this.secrets = secrets == null ? null : new ArrayList<>(secrets);
        return this;
    }

    /**
     * The account's free sandbox (true) or a paid one (false). Left unset, the field is left out, and an account with
     * no card then asks for its free sandbox, any other for a paid one. The free sandbox is 1 vCPU and 1 GB of memory
     * from a template, never charged, for 50 hours a calendar month (UTC), one at a time; it is deleted when the month's
     * hours are used, and every read shows it with {@link Sandbox#free()} true. It takes no snapshot, other vcpus or
     * memoryMb, diskGb, isPublic, networkId, volumes or maxSpend, and never has no end (403 free_sandbox_options, for
     * {@link Sandboxes#NO_END} at an extend too); it lives at most 30 days after its create, extends included (a longer
     * timeoutS: 400 validation_error), and keeps its size (403 free_sandbox_size). redu creates it for requests that
     * come through the redu MCP only: from this client a create of the free sandbox is refused 403
     * free_sandbox_mcp_only. Once made it is used here as any sandbox. 403 free_sandbox_exists while the account has
     * it, 409 free_sandbox_creating while it is being made, 402 free_sandbox_hours_used once the month's hours are used,
     * 403 free_sandbox_unavailable when the account cannot have a free sandbox now (its setup is not complete).
     * {@link SandboxLimits#freeSandbox()} shows its hours. Needs the API version of 1 Dec 2026: an API from before
     * refuses the field (400 validation_error).
     */
    public CreateSandboxInput free(boolean free) {
        this.free = free;
        return this;
    }

    /** The template, or null for a create from a snapshot. */
    public String template() {
        return template;
    }

    /** The snapshot's id, or null for a create from a template. */
    public String snapshot() {
        return snapshot;
    }

    ObjectNode toJson() {
        if (snapshot != null && (vcpus != null || memoryMb != null || diskGb != null)) {
            throw new IllegalArgumentException(
                    "redu: a sandbox made from a snapshot has the snapshot's size: leave out vcpus, memoryMb and diskGb");
        }
        if (networkId != null && networkId.isEmpty()) {
            throw new IllegalArgumentException("redu: networkId is a private network's id (GET /v1/private_networks)");
        }
        if (networkId != null && isPublic) {
            throw new IllegalArgumentException("redu: give isPublic or networkId, not both");
        }
        if (snapshot != null && volumes != null) {
            throw new IllegalArgumentException(
                    "redu: a sandbox made from a snapshot cannot be given volumes at its create: create it from a template");
        }
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (template != null) {
            o.put("template", template);
        } else {
            o.put("snapshot", snapshot);
        }
        if (name != null && !name.isEmpty()) {
            o.put("name", name);
        }
        if (timeoutS != null) {
            o.put("timeout_s", timeoutS);
        }
        if (env != null && !env.isEmpty()) {
            ObjectNode e = o.putObject("env");
            env.forEach(e::put);
        }
        if (isPublic) {
            o.put("public", true);
        }
        if (maxSpend != null) {
            o.put("max_spend", maxSpend);
        }
        if (egress != null) {
            o.set("egress", egress.toJson());
        }
        if (vcpus != null) {
            o.put("vcpus", vcpus);
        }
        if (memoryMb != null) {
            o.put("memory_mb", memoryMb);
        }
        if (diskGb != null) {
            o.put("disk_gb", diskGb);
        }
        if (networkId != null) {
            o.put("network_id", networkId);
        }
        if (volumes != null) {
            ArrayNode a = o.putArray("volumes");
            volumes.forEach(v -> a.add(v.toJson()));
        }
        if (idlePauseS != null) {
            o.put("idle_pause_s", idlePauseS);
        }
        if (secrets != null) {
            o.set("secrets", Sandboxes.secretsJson(secrets));
        }
        if (free != null) {
            o.put("free", free);
        }
        return o;
    }
}

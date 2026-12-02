package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * A sandbox as /v1/sandboxes answers it. Times are ISO 8601 strings, as redu sends them; money is in GBP and
 * floating point.
 *
 * @param status "running" once it can run commands; "paused" or "suspended" after a pause or a suspend; other
 *     values come from the sandbox service
 * @param expiresAt when it is deleted by itself, unless it is extended; null for a sandbox with NO END
 *     ({@link Sandboxes#NO_END}): it runs until it is deleted
 * @param isPublic true for a sandbox made with public: it can have public names and a web terminal
 * @param publicAddress the address inside redu its names forward to, once it has a name; not reachable from the
 *     internet
 * @param dns its public names, on a public sandbox (empty otherwise)
 * @param spend what it has cost so far; null before the redu API version that adds spend caps
 * @param maxSpend its own spend cap, when it was made with one
 * @param spendUpdatedAt when the usage spend comes from was read, or null before the first read; redu reads usage
 *     about every minute, so spend can trail what the sandbox has cost
 * @param maxExpiresAt the latest it can live, however often it is extended: its start plus the platform's longest
 *     life (an account with no card, and the free sandbox, are held to 30 days by their extends); null when there is
 *     none (a sandbox with no end, or a platform with no longest life), and before the redu API version that adds
 *     extend
 * @param fromSnapshot the snapshot it was created from ({@link CreateSandboxInput#fromSnapshot}), or null
 * @param forkedFrom the sandbox it is a copy of ({@link Sandboxes#fork}), or null
 * @param egress what it may connect out to: its rules, the default action and when they were set (a sandbox created
 *     without rules allows everything); null before the redu API version that adds egress rules
 * @param volumes the volumes attached to it ({@link CreateSandboxInput#volumes}); empty when it has none
 * @param resizeRange the sizes a resize of it may ask, or null: redu leaves it out when the sandbox service reported
 *     no range (the general bounds apply: vCPUs 1 to 4, memory 1024 to 8192 MB), and sends it null when the service
 *     reports that the sandbox cannot be resized; both read null here
 * @param idlePauseS seconds without activity before it is paused by itself (0 never pauses it), as the sandbox service
 *     reports it; null when it reports none
 * @param secrets its secrets bound to hosts: each one's name and hosts, never a value; empty when it has none or the
 *     platform says nothing of secrets
 * @param free true for the account's free sandbox ({@link CreateSandboxInput#free}): never charged, its hours limited
 *     each month; false for any other
 */
public record Sandbox(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("template") String template,
        @JsonProperty("status") String status,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("expires_at") String expiresAt,
        @JsonProperty("ip_address") String ipAddress,
        @JsonProperty("public") boolean isPublic,
        @JsonProperty("public_address") String publicAddress,
        @JsonProperty("dns") List<PublicName> dns,
        @JsonProperty("spend") Double spend,
        @JsonProperty("max_spend") Double maxSpend,
        @JsonProperty("spend_updated_at") String spendUpdatedAt,
        @JsonProperty("max_expires_at") String maxExpiresAt,
        @JsonProperty("from_snapshot") String fromSnapshot,
        @JsonProperty("forked_from") String forkedFrom,
        @JsonProperty("egress") SandboxEgress egress,
        @JsonProperty("vcpus") Integer vcpus,
        @JsonProperty("memory_mb") Integer memoryMb,
        @JsonProperty("disk_gb") Integer diskGb,
        @JsonProperty("network_id") String networkId,
        @JsonProperty("volumes") List<SandboxVolume> volumes,
        @JsonProperty("resize_range") SandboxResizeRange resizeRange,
        @JsonProperty("idle_pause_s") Integer idlePauseS,
        @JsonProperty("secrets") List<SecretView> secrets,
        @JsonProperty("free") boolean free) {

    public Sandbox {
        dns = dns == null ? List.of() : List.copyOf(dns);
        volumes = volumes == null ? List.of() : List.copyOf(volumes);
        secrets = secrets == null ? List.of() : List.copyOf(secrets);
    }
}

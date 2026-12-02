package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A background command, as /v1/sandboxes/{id}/commands answers it.
 *
 * @param status {@link #RUNNING}, {@link #EXITED} or {@link #LOST}
 * @param cmdline its command line, as it runs
 * @param pid its process id in the sandbox, once known
 * @param exitCode its exit code once it exited; null while it runs or when a signal ended it
 * @param signal the signal that ended it, if one did
 * @param error how its connection to the sandbox ended, when it is lost
 * @param durationMs in milliseconds, and can carry a fraction
 * @param stdoutBytes how many bytes it has written to stdout so far (the sandbox keeps the last 1 MiB)
 * @param stderrBytes the same for stderr
 */
public record Command(
        @JsonProperty("id") String id,
        @JsonProperty("status") String status,
        @JsonProperty("cmdline") String cmdline,
        @JsonProperty("pid") Integer pid,
        @JsonProperty("exit_code") Integer exitCode,
        @JsonProperty("signal") Integer signal,
        @JsonProperty("error") String error,
        @JsonProperty("started_at") String startedAt,
        @JsonProperty("ended_at") String endedAt,
        @JsonProperty("duration_ms") Double durationMs,
        @JsonProperty("stdout_bytes") long stdoutBytes,
        @JsonProperty("stderr_bytes") long stderrBytes) {

    /** It runs. */
    public static final String RUNNING = "running";
    /** It ended (exitCode, or signal when a signal ended it). */
    public static final String EXITED = "exited";
    /** Its connection to the sandbox ended without an exit (error says how). */
    public static final String LOST = "lost";

    /** Whether it still runs. */
    public boolean isRunning() {
        return RUNNING.equals(status);
    }
}

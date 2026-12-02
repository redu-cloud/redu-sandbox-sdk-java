package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One command's end. stdout and stderr are cut at 64 KiB each.
 *
 * @param exitCode null when the command was ended by a signal
 * @param durationMs in milliseconds, and can carry a fraction: the API passes the engine's figure through
 * @param resumed true when the command resumed the sandbox from suspend before it ran
 */
public record ExecResult(
        @JsonProperty("exit_code") Integer exitCode,
        @JsonProperty("signal") Integer signal,
        @JsonProperty("stdout") String stdout,
        @JsonProperty("stderr") String stderr,
        @JsonProperty("stdout_truncated") boolean stdoutTruncated,
        @JsonProperty("stderr_truncated") boolean stderrTruncated,
        @JsonProperty("duration_ms") Double durationMs,
        @JsonProperty("resumed") boolean resumed) {

    public ExecResult {
        stdout = stdout == null ? "" : stdout;
        stderr = stderr == null ? "" : stderr;
    }
}

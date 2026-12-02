package cloud.redu.sandbox;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One read of a background command: its state, and its output past the offsets asked for. Ask again from
 * stdoutNext and stderrNext; stdoutMore says more is ready at once; stdoutLost counts bytes dropped before the
 * offset asked for (the sandbox keeps the last 1 MiB of each stream). stdout and stderr are text (a UTF-8 character
 * is never cut between two answers).
 */
public record CommandOutput(
        @JsonProperty("command") Command command,
        @JsonProperty("stdout") String stdout,
        @JsonProperty("stderr") String stderr,
        @JsonProperty("stdout_offset") long stdoutOffset,
        @JsonProperty("stdout_next") long stdoutNext,
        @JsonProperty("stdout_lost") long stdoutLost,
        @JsonProperty("stdout_more") boolean stdoutMore,
        @JsonProperty("stderr_offset") long stderrOffset,
        @JsonProperty("stderr_next") long stderrNext,
        @JsonProperty("stderr_lost") long stderrLost,
        @JsonProperty("stderr_more") boolean stderrMore) {

    public CommandOutput {
        stdout = stdout == null ? "" : stdout;
        stderr = stderr == null ? "" : stderr;
    }
}

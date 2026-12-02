package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The body of POST /v1/sandboxes/{id}/commands: a command started in the background, a program and its arguments
 * ({@link #argv}) or a shell command line ({@link #command}).
 *
 * <pre>{@code
 * CommandInput.command("npm run build").cwd("/root/app")
 * }</pre>
 */
public final class CommandInput {
    final List<String> argv;
    final String command;
    Map<String, String> env;
    String cwd;
    String stdin;
    Integer timeoutMs;

    private CommandInput(List<String> argv, String command) {
        this.argv = argv;
        this.command = command;
    }

    /** A program and its arguments, passed unchanged. */
    public static CommandInput argv(String... argv) {
        if (argv == null || argv.length == 0) {
            throw new IllegalArgumentException("redu: argv needs a program");
        }
        return new CommandInput(List.of(argv), null);
    }

    /** A program and its arguments, passed unchanged. */
    public static CommandInput argv(List<String> argv) {
        if (argv == null || argv.isEmpty()) {
            throw new IllegalArgumentException("redu: argv needs a program");
        }
        return new CommandInput(List.copyOf(argv), null);
    }

    /** A command line, run by /bin/sh -c. */
    public static CommandInput command(String command) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("redu: command needs a command line");
        }
        return new CommandInput(null, command);
    }

    /** Environment variables for the command. */
    public CommandInput env(Map<String, String> env) {
        this.env = env == null ? null : new LinkedHashMap<>(env);
        return this;
    }

    /** The folder it runs in. */
    public CommandInput cwd(String cwd) {
        this.cwd = cwd;
        return this;
    }

    /** Sent to its standard input, at most 64 KiB. Empty sends none. */
    public CommandInput stdin(String stdin) {
        this.stdin = stdin;
        return this;
    }

    /** Stops it after this long: at most 3600000 (an hour), which is the default when left out. */
    public CommandInput timeoutMs(int ms) {
        this.timeoutMs = ms;
        return this;
    }

    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (argv != null) {
            ArrayNode a = o.putArray("argv");
            argv.forEach(a::add);
        } else {
            o.put("command", command);
        }
        if (env != null && !env.isEmpty()) {
            ObjectNode e = o.putObject("env");
            env.forEach(e::put);
        }
        if (cwd != null && !cwd.isEmpty()) {
            o.put("cwd", cwd);
        }
        if (stdin != null && !stdin.isEmpty()) {
            o.put("stdin", stdin);
        }
        if (timeoutMs != null) {
            o.put("timeout_ms", timeoutMs);
        }
        return o;
    }
}

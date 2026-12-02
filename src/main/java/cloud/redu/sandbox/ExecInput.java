package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The body of POST /v1/sandboxes/{id}/exec: a program and its arguments ({@link #argv}), or a shell command line
 * ({@link #command}), with options.
 *
 * <pre>{@code
 * ExecInput.command("node -v").cwd("/root").timeoutMs(30000)
 * }</pre>
 */
public final class ExecInput {
    final List<String> argv;
    final String command;
    Map<String, String> env;
    String cwd;
    String stdin;
    Integer timeoutMs;

    ExecInput(List<String> argv, String command) {
        this.argv = argv;
        this.command = command;
    }

    /** A program and its arguments, passed unchanged: 1 to 64 items, the first not empty. */
    public static ExecInput argv(String... argv) {
        if (argv == null || argv.length == 0) {
            throw new IllegalArgumentException("redu: argv needs a program");
        }
        return new ExecInput(List.of(argv), null);
    }

    /** A program and its arguments, passed unchanged. */
    public static ExecInput argv(List<String> argv) {
        if (argv == null || argv.isEmpty()) {
            throw new IllegalArgumentException("redu: argv needs a program");
        }
        return new ExecInput(List.copyOf(argv), null);
    }

    /** A command line, run by /bin/sh -c: up to 16384 characters. */
    public static ExecInput command(String command) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("redu: command needs a command line");
        }
        return new ExecInput(null, command);
    }

    /** Environment variables for the command. */
    public ExecInput env(Map<String, String> env) {
        this.env = env == null ? null : new LinkedHashMap<>(env);
        return this;
    }

    /** The folder it runs in. */
    public ExecInput cwd(String cwd) {
        this.cwd = cwd;
        return this;
    }

    /** Sent to its standard input, at most 64 KiB. Empty sends none. */
    public ExecInput stdin(String stdin) {
        this.stdin = stdin;
        return this;
    }

    /** 1000 to 30000, 30000 when left out. A command never runs longer: start long work in the background. */
    public ExecInput timeoutMs(int ms) {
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

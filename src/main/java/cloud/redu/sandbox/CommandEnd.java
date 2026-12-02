package cloud.redu.sandbox;

/**
 * {@link Sandboxes#waitForCommand}'s answer: the command once it has ended, and all of its output read while
 * following it. stdoutLost and stderrLost count bytes dropped before they were read.
 */
public record CommandEnd(Command command, String stdout, String stderr, long stdoutLost, long stderrLost) {
}

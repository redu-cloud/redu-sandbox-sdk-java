package cloud.redu.sandbox;

/**
 * A command started in the background, with the Idempotency-Key it started under and how many requests it took.
 */
public record StartedCommand(Command command, String idempotencyKey, int attempts) {
    /** The command's id, for {@link Sandboxes#getCommand} and the others. */
    public String id() {
        return command.id();
    }
}

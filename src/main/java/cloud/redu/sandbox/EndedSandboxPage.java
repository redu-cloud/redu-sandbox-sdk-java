package cloud.redu.sandbox;

import java.util.List;

/**
 * One page of ended sandboxes, newest end first ({@link Sandboxes#listEnded}).
 *
 * @param nextCursor asks for the next page ({@link EndedListOptions#cursor}); null on the last one
 */
public record EndedSandboxPage(List<EndedSandbox> sandboxes, String nextCursor) {
    public EndedSandboxPage {
        sandboxes = sandboxes == null ? List.of() : List.copyOf(sandboxes);
    }
}

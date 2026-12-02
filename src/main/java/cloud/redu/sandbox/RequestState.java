package cloud.redu.sandbox;

/**
 * One read of a request that answered 202: still running (done false), or how it ended. A request that ended in a
 * failure is thrown as the {@link ReduException} it ended with, not returned as a state.
 *
 * @param kind null for a workflow id of a shape this client does not know
 * @param message redu's sentence while it is still running
 * @param sandbox set when a create or a fork is done (for a fork: the new copy)
 * @param name set when a public name's add is done
 * @param terminal set when a web terminal's open is done; it carries no password (that was answered once, with the
 *     open's 202)
 * @param terminalClosed set when a terminal's close is done
 * @param extended set when an extend is done
 * @param state set when a pause, a suspend or a resume is done
 * @param snapshot set when a snapshot's take is done
 * @param resized set when a resize is done: the sandbox at its new size
 * @param egress set when a change of egress rules is done: the rules now
 * @param lifecycle set when a lifecycle change is done: the lifecycle after it, and what it changed
 * @param secrets set when a change of secrets is done: the secrets now (names and hosts)
 * @param ssh set when a change of SSH keys is done: the sandbox's SSH now
 * @param build set when a template build's start is done: the build once redu accepted it
 */
public record RequestState(
        boolean done,
        RequestKind kind,
        String workflowId,
        String message,
        Sandbox sandbox,
        PublicName name,
        Terminal terminal,
        TerminalClosed terminalClosed,
        ExtendedSandbox extended,
        SandboxState state,
        SandboxSnapshot snapshot,
        ResizedSandbox resized,
        EgressChange egress,
        LifecycleChanged lifecycle,
        SandboxSecrets secrets,
        SandboxSsh ssh,
        TemplateBuild build) {

    static RequestState running(RequestKind kind, String workflowId, String message) {
        return new RequestState(false, kind, workflowId, message, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    static RequestState ended(RequestKind kind, String workflowId, Object value) {
        return new RequestState(true, kind, workflowId, null,
                value instanceof Sandbox ? (Sandbox) value : null,
                value instanceof PublicName ? (PublicName) value : null,
                value instanceof Terminal ? (Terminal) value : null,
                value instanceof TerminalClosed ? (TerminalClosed) value : null,
                value instanceof ExtendedSandbox ? (ExtendedSandbox) value : null,
                value instanceof SandboxState ? (SandboxState) value : null,
                value instanceof SandboxSnapshot ? (SandboxSnapshot) value : null,
                value instanceof ResizedSandbox ? (ResizedSandbox) value : null,
                value instanceof EgressChange ? (EgressChange) value : null,
                value instanceof LifecycleChanged ? (LifecycleChanged) value : null,
                value instanceof SandboxSecrets ? (SandboxSecrets) value : null,
                value instanceof SandboxSsh ? (SandboxSsh) value : null,
                value instanceof TemplateBuild ? (TemplateBuild) value : null);
    }
}

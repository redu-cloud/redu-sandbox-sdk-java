package cloud.redu.sandbox;

/**
 * What {@link Sandboxes#openTerminal} answers: a {@link TerminalSession} over the platform's websocket (where the
 * platform offers terminals that way: any live sandbox, private ones included), or the {@link Terminal}, the web
 * terminal of a sandbox made with isPublic (elsewhere). Tell them apart with {@link #kind()}, instanceof, or
 * {@link #asSession()} and {@link #asWeb()}.
 *
 * <pre>{@code
 * OpenedTerminal t = client.sandboxes().openTerminal(id);
 * if (t instanceof TerminalSession s) { ... s.url(), s.subprotocols() ... }
 * else if (t instanceof Terminal web) { ... web.url(), web.username(), web.password() ... }
 * }</pre>
 */
public sealed interface OpenedTerminal permits TerminalSession, Terminal {
    /** A terminal over the platform's websocket: a {@link TerminalSession}. */
    String KIND_WEBSOCKET = "websocket";
    /** The web terminal of a public sandbox: a {@link Terminal}. */
    String KIND_WEB = "web";

    /** {@link #KIND_WEBSOCKET} or {@link #KIND_WEB}. */
    String kind();

    /** Where to open it: a websocket url, or the web terminal's https url. */
    String url();

    /** redu's sentence about it. */
    String note();

    /** This terminal as a websocket session, or null when it is the web terminal. */
    default TerminalSession asSession() {
        return this instanceof TerminalSession s ? s : null;
    }

    /** This terminal as the web terminal, or null when it is a websocket session. */
    default Terminal asWeb() {
        return this instanceof Terminal t ? t : null;
    }
}

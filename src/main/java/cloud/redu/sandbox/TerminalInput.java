package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The body of POST /v1/sandboxes/{id}/terminal ({@link Sandboxes#openTerminal}): a terminal over the platform's
 * websocket takes them, the web terminal ignores them. A field left unset is left out (no field: no body), and redu
 * checks the bounds.
 */
public final class TerminalInput {
    private Integer cols;
    private Integer rows;
    private Integer idleTimeoutS;

    /** redu's defaults: 80 columns, 24 rows. */
    public TerminalInput() {
    }

    /** 1 to 1000; 80 by default. */
    public TerminalInput cols(int cols) {
        this.cols = cols;
        return this;
    }

    /** 1 to 1000; 24 by default. */
    public TerminalInput rows(int rows) {
        this.rows = rows;
        return this;
    }

    /** 60 to 3600 seconds with no byte either way before it closes. */
    public TerminalInput idleTimeoutS(int seconds) {
        this.idleTimeoutS = seconds;
        return this;
    }

    /** The body, or null when no field is set. */
    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        if (cols != null) {
            o.put("cols", cols);
        }
        if (rows != null) {
            o.put("rows", rows);
        }
        if (idleTimeoutS != null) {
            o.put("idle_timeout_s", idleTimeoutS);
        }
        return o.isEmpty() ? null : o;
    }
}

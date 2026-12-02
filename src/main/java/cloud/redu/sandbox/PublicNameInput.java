package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** The body of POST /v1/sandboxes/{id}/dns: the port a public name forwards to, and perhaps your own domain. */
public final class PublicNameInput {
    private final int port;
    private String domain;

    private PublicNameInput(int port) {
        this.port = port;
    }

    /** A name for this port (1 to 65535): the port in the sandbox the name forwards plain HTTP and WebSockets to. */
    public static PublicNameInput port(int port) {
        return new PublicNameInput(port);
    }

    /** A domain you verified for your account. Left out: a name is generated under redu.cloud. */
    public PublicNameInput domain(String domain) {
        this.domain = domain;
        return this;
    }

    ObjectNode toJson() {
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.put("port", port);
        if (domain != null && !domain.isEmpty()) {
            o.put("domain", domain);
        }
        return o;
    }
}

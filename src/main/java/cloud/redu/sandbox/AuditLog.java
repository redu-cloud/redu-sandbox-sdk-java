package cloud.redu.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One read of a sandbox's audit log ({@link Sandboxes#auditLog}). Read on from nextSince while more is true, or use
 * {@link Sandboxes#readAuditLog}.
 *
 * @param events oldest first
 * @param nextSince where the next read starts: give it as since
 * @param more true when more of the log may follow nextSince
 */
public record AuditLog(List<AuditEvent> events, long nextSince, boolean more) {

    public AuditLog {
        events = events == null ? List.of() : List.copyOf(events);
    }

    /** A page from the text of redu's answer, or null when the text is not one. */
    static AuditLog parse(String text) {
        AuditJson.Node n;
        try {
            n = AuditJson.parse(text);
        } catch (AuditJson.Invalid e) {
            return null;
        }
        if (n.type() != AuditJson.Type.OBJECT) {
            return null;
        }
        Map<String, AuditJson.Node> f = new HashMap<>();
        for (Map.Entry<String, AuditJson.Node> e : n.fields()) {
            f.put(e.getKey(), e.getValue());
        }
        AuditJson.Node events = f.get("events");
        AuditJson.Node since = f.get("next_since");
        AuditJson.Node more = f.get("more");
        if (events == null || events.type() != AuditJson.Type.ARRAY || since == null
                || since.type() != AuditJson.Type.NUMBER || !since.text().matches("\\d{1,18}") || more == null
                || (more.type() != AuditJson.Type.TRUE && more.type() != AuditJson.Type.FALSE)) {
            return null;
        }
        List<AuditEvent> out = new ArrayList<>();
        for (AuditJson.Node e : events.items()) {
            if (e.type() != AuditJson.Type.OBJECT) {
                return null;
            }
            AuditEvent ev;
            try {
                ev = AuditEvent.of(text.substring(e.from(), e.to()), e);
            } catch (AuditJson.Invalid x) {
                return null;
            }
            out.add(ev);
        }
        return new AuditLog(out, Long.parseLong(since.text()), more.type() == AuditJson.Type.TRUE);
    }
}

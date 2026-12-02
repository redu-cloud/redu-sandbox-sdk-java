package cloud.redu.sandbox;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The one ObjectMapper, and small readers of redu's answers. */
final class Json {
    static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, true);

    private Json() {
    }

    /** The body as JSON, or null when it is not JSON. */
    static JsonNode tree(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    /** The body as a JSON object, or null when it is not one. */
    static ObjectNode object(byte[] body) {
        JsonNode n = tree(body);
        return n instanceof ObjectNode ? (ObjectNode) n : null;
    }

    /** Whether the body is JSON (blank counts as none, which is not checked here). */
    static boolean valid(byte[] body) {
        return tree(body) != null;
    }

    /** Whether the object has this field as a non-empty string. */
    static boolean hasString(JsonNode m, String k) {
        JsonNode v = m.get(k);
        return v != null && v.isTextual() && !v.asText().isEmpty();
    }

    /** The field as a string when it is one, else null. */
    static String string(JsonNode m, String k) {
        JsonNode v = m.get(k);
        return v != null && v.isTextual() ? v.asText() : null;
    }

    /** The node decoded as T, or null when it does not decode. */
    static <T> T decode(JsonNode n, Class<T> type) {
        if (n == null || n.isNull()) {
            return null;
        }
        try {
            return MAPPER.treeToValue(n, type);
        } catch (Exception e) {
            return null;
        }
    }
}

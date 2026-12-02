package cloud.redu.sandbox;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JSON of an audit log's answer (GET /v1/sandboxes/{id}/audit), read here rather than by Jackson because each
 * record is hashed as the sandbox service wrote it: every value keeps the text it spans, a number keeps its text,
 * and a string keeps a lone surrogate (which a program in the sandbox can put in a record it reports) as it is.
 * Strict JSON otherwise: no NaN, no trailing comma, no comment.
 */
final class AuditJson {
    /** The deepest nesting read: the sandbox service's own JSON (Python's) cannot write a record nested near this deep. */
    static final int MAX_DEPTH = 1000;

    /** Python sorts a dict's keys by code point (a lone surrogate is a code point of its own). */
    static final Comparator<String> BY_CODE_POINT = AuditJson::compareCodePoints;

    /** A text that is not JSON this reader takes. */
    static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        Invalid(String message) {
            super("not a JSON text: " + message);
        }
    }

    enum Type { OBJECT, ARRAY, STRING, NUMBER, TRUE, FALSE, NULL }

    /**
     * One value of a JSON text: its type, the characters it spans (from up to to), and an object's [key, node] pairs
     * in their order, an array's nodes, a string's characters (UTF-16, a lone surrogate as it is), a number's text.
     */
    record Node(Type type, int from, int to, List<Map.Entry<String, Node>> fields, List<Node> items, String text) {
    }

    private final String s;
    private int pos;

    private AuditJson(String s) {
        this.s = s;
    }

    /** The bytes of an answer as text: UTF-8, strictly (a byte sequence that is not UTF-8 is Invalid). */
    static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new Invalid("text that is not UTF-8");
        }
    }

    /** The node of a whole JSON text (one value, with white space around it). */
    static Node parse(String text) {
        AuditJson r = new AuditJson(text);
        Node n = r.value(0);
        r.space();
        if (r.pos != text.length()) {
            throw new Invalid("text after the JSON value, at character " + r.pos);
        }
        return n;
    }

    /**
     * The text the chain hashes: the value as Python's json.dumps(value, sort_keys=True, separators=(",", ":")) writes
     * it, leaving out the object's own key without (keys sorted by code point at every level, no white space, ASCII
     * only, floats as Python writes them).
     */
    static String canonical(Node n, String without) {
        StringBuilder out = new StringBuilder();
        write(n, without, out);
        return out.toString();
    }

    private static void write(Node n, String without, StringBuilder out) {
        switch (n.type()) {
            case OBJECT: {
                // a key given twice keeps its last value, as Python's json does
                TreeMap<String, Node> fields = new TreeMap<>(BY_CODE_POINT);
                for (Map.Entry<String, Node> f : n.fields()) {
                    if (!f.getKey().equals(without)) {
                        fields.put(f.getKey(), f.getValue());
                    }
                }
                out.append('{');
                boolean first = true;
                for (Map.Entry<String, Node> f : fields.entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    quote(f.getKey(), out);
                    out.append(':');
                    write(f.getValue(), null, out);
                }
                out.append('}');
                break;
            }
            case ARRAY: {
                out.append('[');
                for (int i = 0; i < n.items().size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(n.items().get(i), null, out);
                }
                out.append(']');
                break;
            }
            case STRING:
                quote(n.text(), out);
                break;
            case NUMBER:
                out.append(number(n.text()));
                break;
            default:
                out.append(n.type().name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    static boolean isFloat(String text) {
        return text.indexOf('.') >= 0 || text.indexOf('e') >= 0 || text.indexOf('E') >= 0;
    }

    /**
     * A JSON number as Python writes the value json.loads reads from it: a whole number's digits (0 for -0), or the
     * float's repr (Infinity past the largest float).
     */
    static String number(String text) {
        if (!isFloat(text)) {
            return text.equals("-0") ? "0" : text;
        }
        return pythonFloat(Double.parseDouble(text));
    }

    /**
     * Python's repr of a float: its shortest digits that read back as the same float, in fixed notation from 1e-4 up
     * to below 1e16 (with ".0" for a whole number), in exponent notation (1e+16, 2.5e-07) outside.
     */
    static String pythonFloat(double f) {
        if (Double.isNaN(f)) {
            return "NaN";
        }
        if (Double.isInfinite(f)) {
            return f > 0 ? "Infinity" : "-Infinity";
        }
        if (f == 0.0) {
            return 1.0 / f < 0 ? "-0.0" : "0.0";
        }
        BigDecimal d = shortest(Math.abs(f));
        String digits = d.unscaledValue().toString();
        int point = digits.length() - d.scale();
        digits = digits.replaceAll("0+$", "");
        int n = digits.length();
        String t;
        if (point <= -4 || point > 16) {
            int exp = point - 1;
            t = (n == 1 ? digits : digits.charAt(0) + "." + digits.substring(1)) + "e" + (exp < 0 ? "-" : "+")
                    + (Math.abs(exp) < 10 ? "0" : "") + Math.abs(exp);
        } else if (point <= 0) {
            t = "0." + "0".repeat(-point) + digits;
        } else if (point >= n) {
            t = digits + "0".repeat(point - n) + ".0";
        } else {
            t = digits.substring(0, point) + "." + digits.substring(point);
        }
        return f < 0 ? "-" + t : t;
    }

    /**
     * The shortest decimal that reads back as a positive float, as Python's repr finds it: the fewest digits, and of
     * those the nearest. At each length the nearest decimal is tried, and, when it falls below the float, the next
     * one up, which a power of two's narrower gap below can make the only one that reads back. Double.toString is
     * not used: before Java 19 it can write more digits than the shortest.
     */
    private static BigDecimal shortest(double f) {
        BigDecimal exact = new BigDecimal(f);
        for (int p = 1; p <= 17; p++) {
            BigDecimal near = exact.round(new MathContext(p, RoundingMode.HALF_EVEN));
            if (Double.parseDouble(near.toString()) == f) {
                return near;
            }
            if (near.compareTo(exact) < 0) {
                BigDecimal up = near.add(near.ulp());
                if (Double.parseDouble(up.toString()) == f) {
                    return up;
                }
            }
        }
        return exact.round(new MathContext(17, RoundingMode.HALF_EVEN));
    }

    /**
     * A string as Python's json.dumps writes it with ensure_ascii: \" \\ \b \f \n \r \t, space to ~ as they are, every
     * other UTF-16 unit as \\uXXXX in lowercase hex (so a character past U+FFFF is its surrogate pair).
     */
    static void quote(String v, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\b':
                    out.append("\\b");
                    break;
                case '\f':
                    out.append("\\f");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    if (c >= 0x20 && c <= 0x7e) {
                        out.append(c);
                    } else {
                        out.append("\\u");
                        String h = Integer.toHexString(c);
                        out.append("0".repeat(4 - h.length())).append(h);
                    }
            }
        }
        out.append('"');
    }

    static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    // -- the reader ---------------------------------------------------------------------------------------------------

    private void space() {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return;
            }
            pos++;
        }
    }

    private char at(int i) {
        return i < s.length() ? s.charAt(i) : '\0';
    }

    private Node value(int depth) {
        if (depth > MAX_DEPTH) {
            throw new Invalid("nested deeper than " + MAX_DEPTH);
        }
        space();
        int from = pos;
        if (pos >= s.length()) {
            throw new Invalid("no JSON value at character " + pos);
        }
        char c = s.charAt(pos);
        switch (c) {
            case '{':
                return object(from, depth);
            case '[':
                return array(from, depth);
            case '"': {
                String v = string();
                return new Node(Type.STRING, from, pos, null, null, v);
            }
            case 't':
                return word("true", Type.TRUE, from);
            case 'f':
                return word("false", Type.FALSE, from);
            case 'n':
                return word("null", Type.NULL, from);
            default:
                return number(from);
        }
    }

    private Node object(int from, int depth) {
        pos++;
        List<Map.Entry<String, Node>> fields = new ArrayList<>();
        space();
        if (at(pos) == '}') {
            pos++;
            return new Node(Type.OBJECT, from, pos, fields, null, null);
        }
        while (true) {
            space();
            if (at(pos) != '"' || pos >= s.length()) {
                throw new Invalid("an object key must be a string, at character " + pos);
            }
            String key = string();
            space();
            if (at(pos) != ':' || pos >= s.length()) {
                throw new Invalid("expected : at character " + pos);
            }
            pos++;
            fields.add(Map.entry(key, value(depth + 1)));
            space();
            char c = at(pos);
            boolean end = pos >= s.length();
            pos++;
            if (!end && c == '}') {
                return new Node(Type.OBJECT, from, pos, fields, null, null);
            }
            if (end || c != ',') {
                throw new Invalid("expected , or } at character " + (pos - 1));
            }
        }
    }

    private Node array(int from, int depth) {
        pos++;
        List<Node> items = new ArrayList<>();
        space();
        if (at(pos) == ']' && pos < s.length()) {
            pos++;
            return new Node(Type.ARRAY, from, pos, null, items, null);
        }
        while (true) {
            items.add(value(depth + 1));
            space();
            char c = at(pos);
            boolean end = pos >= s.length();
            pos++;
            if (!end && c == ']') {
                return new Node(Type.ARRAY, from, pos, null, items, null);
            }
            if (end || c != ',') {
                throw new Invalid("expected , or ] at character " + (pos - 1));
            }
        }
    }

    private Node word(String w, Type type, int from) {
        if (!s.startsWith(w, pos)) {
            throw new Invalid("no JSON value at character " + pos);
        }
        pos += w.length();
        return new Node(type, from, pos, null, null, null);
    }

    /** -?(0|[1-9][0-9]*)(.[0-9]+)?([eE][-+]?[0-9]+)?, as JSON writes a number. */
    private Node number(int from) {
        int i = pos;
        if (at(i) == '-') {
            i++;
        }
        if (at(i) == '0' && i < s.length()) {
            i++;
        } else if (at(i) >= '1' && at(i) <= '9' && i < s.length()) {
            while (i < s.length() && Character.isDigit(at(i)) && at(i) < 0x80) {
                i++;
            }
        } else {
            throw new Invalid("no JSON value at character " + pos);
        }
        if (at(i) == '.' && i < s.length()) {
            int d = ++i;
            while (i < s.length() && at(i) >= '0' && at(i) <= '9') {
                i++;
            }
            if (i == d) {
                throw new Invalid("a number with no digit after its point, at character " + pos);
            }
        }
        if ((at(i) == 'e' || at(i) == 'E') && i < s.length()) {
            i++;
            if (at(i) == '+' || at(i) == '-') {
                i++;
            }
            int d = i;
            while (i < s.length() && at(i) >= '0' && at(i) <= '9') {
                i++;
            }
            if (i == d) {
                throw new Invalid("a number with no digit in its exponent, at character " + pos);
            }
        }
        String text = s.substring(pos, i);
        pos = i;
        return new Node(Type.NUMBER, from, pos, null, null, text);
    }

    /** A string's characters, its escapes read as Python's json reads them (a lone surrogate stays as it is). */
    private String string() {
        StringBuilder out = new StringBuilder();
        pos++;
        while (true) {
            if (pos >= s.length()) {
                throw new Invalid("a string that does not end");
            }
            char c = s.charAt(pos);
            if (c == '"') {
                pos++;
                return out.toString();
            }
            if (c == '\\') {
                char e = at(pos + 1);
                pos += 2;
                switch (e) {
                    case '"':
                    case '\\':
                    case '/':
                        out.append(e);
                        break;
                    case 'b':
                        out.append('\b');
                        break;
                    case 'f':
                        out.append('\f');
                        break;
                    case 'n':
                        out.append('\n');
                        break;
                    case 'r':
                        out.append('\r');
                        break;
                    case 't':
                        out.append('\t');
                        break;
                    case 'u':
                        out.append((char) hex4(pos));
                        pos += 4;
                        break;
                    default:
                        throw new Invalid("a bad escape at character " + (pos - 2));
                }
                continue;
            }
            if (c < 0x20) {
                throw new Invalid("a control character in a string, at character " + pos);
            }
            out.append(c);
            pos++;
        }
    }

    private int hex4(int i) {
        if (i + 4 > s.length()) {
            throw new Invalid("a bad \\u escape at character " + (i - 2));
        }
        int v = 0;
        for (int k = i; k < i + 4; k++) {
            int d = Character.digit(s.charAt(k), 16);
            if (d < 0 || s.charAt(k) >= 0x80) {
                throw new Invalid("a bad \\u escape at character " + (i - 2));
            }
            v = v * 16 + d;
        }
        return v;
    }
}

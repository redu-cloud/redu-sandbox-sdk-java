package cloud.redu.sandbox;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * A check of a sandbox's audit log's hash chain, exactly as redu describes it (GET /v1/capabilities, sandboxes
 * audit_log): seq counts 1, 2, 3 without gaps; prev is the h of the record before, 64 zeros for seq 1; and h is the
 * SHA-256, in lowercase hex, of the record without its h, written as Python's json.dumps(record, sort_keys=True,
 * separators=(",", ":")) writes it (keys sorted at every level, no white space, ASCII only with escapes in lowercase
 * hex, floats as Python writes them), as UTF-8.
 *
 * <pre>{@code
 * AuditChain chain = new AuditChain();
 * sandboxes.readAuditLog(id, chain::add); // AuditChainException where the chain breaks
 * System.out.println(chain.checked() + " records checked, " + chain.withheld() + " withheld");
 * }</pre>
 *
 * <p>A withheld record's own text is not answered, so its h cannot be checked; the order across it can (its seq, prev
 * and h). Read from since 0 to check from the first record, or start from the seq and h of the last record checked
 * before. A page read with kinds leaves the records of other kinds out: check each record's own h with
 * {@link #verifyEach}. The chain has no key or signature: it shows a record changed or removed in the middle, not a
 * log cut at its end or replaced as a whole. Not safe to share across threads.
 */
public final class AuditChain {
    /** The prev of the log's first record. */
    public static final String GENESIS = "0".repeat(64);

    private static final Pattern HASH = Pattern.compile("^[0-9a-f]{64}$");

    private long seq;
    private String h;
    private long checked;
    private long withheld;

    /** A check from the log's first record (as a read from since 0 gives it). */
    public AuditChain() {
        this(0, GENESIS);
    }

    /** A check that goes on after the record seq, whose h is h (0 and {@link #GENESIS}: the log's start). */
    public AuditChain(long seq, String h) {
        if (seq < 0) {
            throw new IllegalArgumentException("redu: seq cannot be negative");
        }
        if (h == null || !HASH.matcher(h).matches()) {
            throw new IllegalArgumentException("redu: h is 64 lowercase hex characters");
        }
        this.seq = seq;
        this.h = h;
    }

    /** The seq of the last record checked. */
    public long seq() {
        return seq;
    }

    /** The h of the last record checked. */
    public String h() {
        return h;
    }

    /** How many records' own h were checked. */
    public long checked() {
        return checked;
    }

    /** How many withheld records the order was checked across. */
    public long withheld() {
        return withheld;
    }

    /** The next event of the log, in order. Throws {@link AuditChainException} at a break, and then nothing changes. */
    public AuditChain add(AuditEvent event) {
        long s = event.seq();
        if (s != seq + 1) {
            throw new AuditChainException(s, AuditChainException.Reason.SEQ,
                    "Record " + s + " does not follow record " + seq + ".");
        }
        if (!h.equals(event.prev())) {
            throw new AuditChainException(s, AuditChainException.Reason.PREV, "Record " + s
                    + "'s prev is not the h of record " + seq + ": a record before it was changed or removed.");
        }
        if (event.isWithheld()) {
            if (event.h() == null || !HASH.matcher(event.h()).matches()) {
                throw new AuditChainException(s, AuditChainException.Reason.UNREADABLE,
                        "Withheld record " + s + " carries no h to go on from.");
            }
            withheld++;
        } else {
            check(event);
            checked++;
        }
        seq = s;
        h = event.h();
        return this;
    }

    /**
     * The chain of events, in order, from the log's first record: the AuditChain at their end, or
     * {@link AuditChainException} at the first break.
     */
    public static AuditChain verify(Iterable<AuditEvent> events) {
        return verify(events, 0, GENESIS);
    }

    /** {@link #verify(Iterable)} from the record after seq, whose h is h. */
    public static AuditChain verify(Iterable<AuditEvent> events, long seq, String h) {
        AuditChain chain = new AuditChain(seq, h);
        for (AuditEvent e : events) {
            chain.add(e);
        }
        return chain;
    }

    /**
     * Each record's own h only, not the order: for a page read with kinds, which leaves the other kinds out. Withheld
     * records are passed over. Returns how many records were checked, or throws {@link AuditChainException} (HASH or
     * UNREADABLE).
     */
    public static long verifyEach(Iterable<AuditEvent> events) {
        long n = 0;
        for (AuditEvent e : events) {
            if (!e.isWithheld()) {
                check(e);
                n++;
            }
        }
        return n;
    }

    /** One whole record's own h: throws {@link AuditChainException} (HASH, or UNREADABLE when its text is not one). */
    public static void check(AuditEvent event) {
        String got;
        try {
            got = digest(event.text());
        } catch (IllegalArgumentException e) {
            throw new AuditChainException(event.seq(), AuditChainException.Reason.UNREADABLE,
                    "Record " + event.seq() + " cannot be read: " + e.getMessage() + ".");
        }
        if (!got.equals(event.h())) {
            throw new AuditChainException(event.seq(), AuditChainException.Reason.HASH,
                    "Record " + event.seq() + "'s h is not the SHA-256 of its text: it was changed.");
        }
    }

    /**
     * The h a record's JSON text gives: the SHA-256, in lowercase hex, of {@link #canonical}. Throws
     * IllegalArgumentException when the text is not a JSON object.
     */
    public static String digest(String text) {
        byte[] sum;
        try {
            sum = MessageDigest.getInstance("SHA-256").digest(canonical(text).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java platform", e);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : sum) {
            hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return hex.toString();
    }

    /**
     * What the h of a record's JSON text covers: the record without its h, as Python's json.dumps(record,
     * sort_keys=True, separators=(",", ":")) writes it. Throws IllegalArgumentException when the text is not a JSON
     * object.
     */
    public static String canonical(String text) {
        AuditJson.Node n;
        try {
            n = AuditJson.parse(text);
        } catch (AuditJson.Invalid e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        if (n.type() != AuditJson.Type.OBJECT) {
            throw new IllegalArgumentException("not a JSON text: a record is a JSON object");
        }
        return AuditJson.canonical(n, "h");
    }
}

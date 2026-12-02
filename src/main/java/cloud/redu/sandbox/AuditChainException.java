package cloud.redu.sandbox;

/**
 * A break in an audit log's hash chain ({@link AuditChain}), at the first record where it does not hold:
 * {@link #seq()} is that record's, and {@link #reason()} says what failed. Not an answer of redu's, so not a
 * {@link ReduException}.
 */
public final class AuditChainException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** What failed at the record. */
    public enum Reason {
        /** Its seq does not follow the record before. */
        SEQ,
        /** Its prev is not the h of the record before: a record before it was changed or removed. */
        PREV,
        /** Its h is not the SHA-256 of its text: it was changed. */
        HASH,
        /** Its text is not a record, or a withheld record carries no h to go on from. */
        UNREADABLE
    }

    private final long seq;
    private final Reason reason;

    AuditChainException(long seq, Reason reason, String message) {
        super(message);
        this.seq = seq;
        this.reason = reason;
    }

    /** The seq of the record where the chain breaks. */
    public long seq() {
        return seq;
    }

    /** What failed there. */
    public Reason reason() {
        return reason;
    }
}

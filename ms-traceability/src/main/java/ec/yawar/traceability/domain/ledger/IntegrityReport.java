package ec.yawar.traceability.domain.ledger;

import java.util.List;

/**
 * Result of checking some rows of the hash chain.
 *
 * @param checkedRows          rows found correct
 * @param lastPosition         last position written in the ledger
 * @param nextPosition         where to go on; null when the end or a broken row was reached
 * @param firstBrokenPosition  null when nothing is broken
 */
public record IntegrityReport(long checkedRows, long lastPosition, Long nextPosition, Long firstBrokenPosition,
        Reason reason) {

    public enum Reason { HASH_MISMATCH, BROKEN_LINK, MISSING_POSITION }

    public boolean valid() {
        return firstBrokenPosition == null;
    }

    public boolean finished() {
        return nextPosition == null;
    }

    /**
     * Checks a batch.
     *
     * @param before the row before the first one to check (or {@link LedgerHead#GENESIS})
     * @param rows   the rows that exist after {@code before}, in order, {@code limit} at most
     * @param head   the last row, as the ledger remembers it
     */
    public static IntegrityReport of(LedgerHead before, List<LedgerEntry> rows, int limit, LedgerHead head) {
        return new IntegrityReport(0, 0, null, null, null);   // red: not implemented yet
    }
}

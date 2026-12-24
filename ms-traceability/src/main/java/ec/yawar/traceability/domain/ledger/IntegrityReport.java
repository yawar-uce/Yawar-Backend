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
        LedgerHead last = before;
        for (LedgerEntry row : rows) {
            long expected = last.position() + 1;
            long checked = last.position() - before.position();
            if (row.position() != expected && expected <= head.position()) {
                return broken(checked, head, expected, Reason.MISSING_POSITION);
            }
            if (!row.isIntact()) {
                return broken(checked, head, row.position(), Reason.HASH_MISMATCH);
            }
            boolean fitsTheHead = row.position() != head.position() || row.hash().equals(head.hash());
            if (row.position() > head.position() || !row.previousHash().equals(last.hash()) || !fitsTheHead) {
                return broken(checked, head, row.position(), Reason.BROKEN_LINK);
            }
            last = row.asHead();
        }
        long checked = last.position() - before.position();
        if (last.position() >= head.position()) {
            return new IntegrityReport(checked, head.position(), null, null, null);
        }
        return rows.size() < limit ? broken(checked, head, last.position() + 1, Reason.MISSING_POSITION)
                : new IntegrityReport(checked, head.position(), last.position() + 1, null, null);
    }

    private static IntegrityReport broken(long checked, LedgerHead head, long position, Reason reason) {
        return new IntegrityReport(checked, head.position(), null, position, reason);
    }
}

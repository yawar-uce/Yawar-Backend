package ec.yawar.traceability.application.query;

import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Port to the reads of the ledger. */
public interface LedgerQueries {

    /** Filters combine with AND; a null one does not count. {@code from} is included and {@code before} is not. */
    record Filter(String eventType, String aggregateId, Instant from, Instant before) {
    }

    /** The last one recorded first. */
    Page<LedgerEntry> list(Filter filter, int page, int size);

    /** The oldest event first, after {@code previous} (null: from the first one). */
    List<LedgerEntry> next(Filter filter, LedgerEntry previous, int limit);

    LedgerHead head();

    /** The row at that position, as the one before the next. */
    Optional<LedgerHead> at(long position);

    /** Rows after {@code position}, in the order of the ledger. */
    List<LedgerEntry> rowsAfter(long position, int limit);
}

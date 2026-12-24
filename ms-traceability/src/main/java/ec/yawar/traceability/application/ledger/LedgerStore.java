package ec.yawar.traceability.application.ledger;

import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.util.UUID;

/** Port to the append-only ledger. Every method runs in the transaction of the caller. */
public interface LedgerStore {

    /** The last row. It stays locked until the transaction ends, so only one writer at a time chains a row to it. */
    LedgerHead lockHead();

    boolean contains(UUID eventId);

    void append(LedgerEntry entry);
}

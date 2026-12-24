package ec.yawar.traceability.application.chain;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Builds the projection again from the ledger when the code that reads the events has changed. It works in short
 * transactions, so the events that arrive meanwhile wait very little.
 */
@Service
public class RebuildChains {

    /** Raise it when {@code ChainBuilder}, {@code ChainEvent#refs()} or the tables of the projection change. */
    public static final int VERSION = 1;

    private static final int EVENTS = 500;
    private static final int UNITS = 50;

    private final UnitChains chains;
    private final ChainStore store;
    private final TransactionTemplate transaction;

    RebuildChains(UnitChains chains, ChainStore store, TransactionTemplate transaction) {
        this.chains = chains;
        this.store = store;
        this.transaction = transaction;
    }

    /** @return whether it was built again */
    public boolean runIfOutdated() {
        if (transaction.execute(status -> store.version()) >= VERSION) {
            return false;
        }
        Optional<Long> position = Optional.of(0L);
        while (position.isPresent()) {
            position = chains.reindexAfter(position.get(), EVENTS);
        }
        Optional<UUID> unit = chains.rebuildAfter(null, UNITS);
        while (unit.isPresent()) {
            unit = chains.rebuildAfter(unit.get(), UNITS);
        }
        transaction.executeWithoutResult(status -> {
            store.forgetUnknownUnits();
            store.setVersion(VERSION);
        });
        return true;
    }
}

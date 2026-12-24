package ec.yawar.traceability.application.chain;

import org.springframework.stereotype.Service;

/** Builds the projection again from the ledger when the code that reads the events has changed. */
@Service
public class RebuildChains {

    /** Raise it when {@code ChainBuilder}, {@code ChainEvent#refs()} or the tables of the projection change. */
    public static final int VERSION = 1;

    /** @return whether it was built again */
    public boolean runIfOutdated() {
        return false;   // red: not implemented yet
    }
}

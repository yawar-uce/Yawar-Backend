package ec.yawar.traceability.domain.ledger;

/** The last row of the ledger: what the next one is chained to. */
public record LedgerHead(long position, String hash) {

    /** Before the first row: position 0 and 64 zeros. */
    public static final LedgerHead GENESIS = new LedgerHead(0, "0".repeat(64));
}

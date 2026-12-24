package ec.yawar.traceability.domain.ledger;

import java.time.Instant;

/** One row of the ledger, chained to the one before by its hash. */
public record LedgerEntry(long position, DomainEvent event, Instant recordedAt, String previousHash, String hash) {

    /** The row that follows {@code head}. */
    public static LedgerEntry after(LedgerHead head, DomainEvent event, Instant recordedAt) {
        return new LedgerEntry(0, event, recordedAt, "", "");   // red: not implemented yet
    }

    /** Whether the content is still the one that was hashed. */
    public boolean isIntact() {
        return false;   // red: not implemented yet
    }

    public LedgerHead asHead() {
        return new LedgerHead(position, hash);
    }
}

package ec.yawar.traceability.application.ledger;

import ec.yawar.traceability.application.chain.UnitChains;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Writes one event at the end of the ledger, once, and brings the chains it changes up to date. */
@Service
public class RecordEvent {

    private final LedgerStore ledger;
    private final UnitChains chains;
    private final Clock clock;

    RecordEvent(LedgerStore ledger, UnitChains chains, Clock clock) {
        this.ledger = ledger;
        this.chains = chains;
        this.clock = clock;
    }

    /** @return false when the ledger already holds the event (the inbox forgets after 30 days, the ledger does not) */
    @Transactional
    public boolean record(DomainEvent event) {
        LedgerHead head = ledger.lockHead();
        if (ledger.contains(event.eventId())) {
            return false;
        }
        LedgerEntry entry = LedgerEntry.after(head, event, clock.instant());
        ledger.append(entry);
        chains.follow(entry.position());
        return true;
    }
}

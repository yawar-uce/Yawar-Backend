package ec.yawar.traceability.application.ledger;

import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Writes one event at the end of the ledger, once. */
@Service
public class RecordEvent {

    private final LedgerStore ledger;
    private final Clock clock;

    RecordEvent(LedgerStore ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock;
    }

    /** @return false when the ledger already holds the event (the inbox forgets after 30 days, the ledger does not) */
    @Transactional
    public boolean record(DomainEvent event) {
        LedgerHead head = ledger.lockHead();
        if (ledger.contains(event.eventId())) {
            return false;
        }
        ledger.append(LedgerEntry.after(head, event, clock.instant()));
        return true;
    }
}

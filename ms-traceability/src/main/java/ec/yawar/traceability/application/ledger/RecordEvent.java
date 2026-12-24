package ec.yawar.traceability.application.ledger;

import ec.yawar.traceability.domain.ledger.DomainEvent;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Writes one event at the end of the ledger, once. */
@Service
public class RecordEvent {

    private final Clock clock;

    RecordEvent(Clock clock) {
        this.clock = clock;
    }

    /** @return false when the ledger already holds the event (the inbox forgets after 30 days, the ledger does not) */
    @Transactional
    public boolean record(DomainEvent event) {
        return false;   // red: not implemented yet
    }
}

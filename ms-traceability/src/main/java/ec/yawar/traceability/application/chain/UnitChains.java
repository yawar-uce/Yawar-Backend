package ec.yawar.traceability.application.chain;

import ec.yawar.traceability.domain.chain.UnitChain;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Keeps the chains up to date with the ledger and reads one of them in full. */
@Service
public class UnitChains {

    /** Brings the chains that the row at {@code position} changes up to date, in the transaction that wrote it. */
    @Transactional
    public void follow(long position) {
        // red: not implemented yet
    }

    /** The whole chain, with the excursions of its fridges. Empty when no event names the unit. */
    @Transactional(readOnly = true)
    public Optional<UnitChain> find(UUID unit) {
        return Optional.empty();   // red: not implemented yet
    }
}

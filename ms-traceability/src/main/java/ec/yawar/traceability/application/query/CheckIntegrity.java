package ec.yawar.traceability.application.query;

import ec.yawar.traceability.domain.ledger.IntegrityReport;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Recomputes the hash chain, a limited number of rows per call. */
@Service
public class CheckIntegrity {

    private final LedgerQueries ledger;
    private final int batchSize;

    CheckIntegrity(LedgerQueries ledger, @Value("${yawar.traceability.integrity.batch-size:5000}") int batchSize) {
        this.ledger = ledger;
        this.batchSize = batchSize;
    }

    /** One snapshot for every read: rows that arrive meanwhile are not taken for inserted ones. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public IntegrityReport from(long position) {
        LedgerHead head = ledger.head();
        if (position > head.position() + 1) {
            return new IntegrityReport(0, head.position(), null, null, null);
        }
        Optional<LedgerHead> before = position == 1 ? Optional.of(LedgerHead.GENESIS) : ledger.at(position - 1);
        return before.map(row -> IntegrityReport.of(row, ledger.rowsAfter(row.position(), batchSize), batchSize, head))
                .orElseGet(() -> new IntegrityReport(0, head.position(), null, position - 1,
                        IntegrityReport.Reason.MISSING_POSITION));
    }
}

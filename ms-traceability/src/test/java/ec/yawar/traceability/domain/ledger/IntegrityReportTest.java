package ec.yawar.traceability.domain.ledger;

import static ec.yawar.traceability.domain.ledger.IntegrityReport.Reason.BROKEN_LINK;
import static ec.yawar.traceability.domain.ledger.IntegrityReport.Reason.HASH_MISMATCH;
import static ec.yawar.traceability.domain.ledger.IntegrityReport.Reason.MISSING_POSITION;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IntegrityReportTest {

    private final List<LedgerEntry> rows = new ArrayList<>();
    private LedgerHead head = LedgerHead.GENESIS;

    @BeforeEach
    void fiveRows() {
        for (int i = 0; i < 5; i++) {
            LedgerEntry row = LedgerEntry.after(head, event("{\"n\":" + i + "}"), Instant.EPOCH);
            rows.add(row);
            head = row.asHead();
        }
    }

    @Test
    void aWholeLedgerIsValid() {
        assertThat(check(rows)).isEqualTo(new IntegrityReport(5, 5, null, null, null));
        assertThat(check(rows).valid()).isTrue();
        assertThat(check(rows).finished()).isTrue();
    }

    @Test
    void anEmptyLedgerIsValid() {
        assertThat(IntegrityReport.of(LedgerHead.GENESIS, List.of(), 10, LedgerHead.GENESIS))
                .isEqualTo(new IntegrityReport(0, 0, null, null, null));
    }

    @Test
    void aLongLedgerIsCheckedInBatches() {
        IntegrityReport first = IntegrityReport.of(LedgerHead.GENESIS, rows.subList(0, 3), 3, head);
        assertThat(first).isEqualTo(new IntegrityReport(3, 5, 4L, null, null));
        assertThat(first.finished()).isFalse();

        assertThat(IntegrityReport.of(rows.get(2).asHead(), rows.subList(3, 5), 3, head))
                .isEqualTo(new IntegrityReport(2, 5, null, null, null));
        assertThat(IntegrityReport.of(LedgerHead.GENESIS, rows, 5, head).finished())
                .as("the batch ends exactly at the last row").isTrue();
    }

    @Test
    void aChangedRowIsTheFirstBrokenOne() {
        LedgerEntry row = rows.get(2);
        rows.set(2, new LedgerEntry(3, event("{\"n\":99}"), row.recordedAt(), row.previousHash(), row.hash()));

        assertThat(check(rows)).isEqualTo(new IntegrityReport(2, 5, null, 3L, HASH_MISMATCH));
        assertThat(check(rows).valid()).isFalse();
    }

    @Test
    void aRowChangedWithItsHashBreaksTheNextOne() {
        rows.set(2, LedgerEntry.after(rows.get(1).asHead(), event("{\"n\":99}"), Instant.EPOCH));

        assertThat(check(rows)).isEqualTo(new IntegrityReport(3, 5, null, 4L, BROKEN_LINK));
    }

    @Test
    void theLastRowChangedWithItsHashDoesNotFitTheHead() {
        rows.set(4, LedgerEntry.after(rows.get(3).asHead(), event("{\"n\":99}"), Instant.EPOCH));

        assertThat(check(rows)).isEqualTo(new IntegrityReport(4, 5, null, 5L, BROKEN_LINK));
    }

    @Test
    void aRemovedRowIsMissingAlsoAtTheEnd() {
        List<LedgerEntry> middle = new ArrayList<>(rows);
        middle.remove(1);
        assertThat(check(middle)).isEqualTo(new IntegrityReport(1, 5, null, 2L, MISSING_POSITION));

        assertThat(check(rows.subList(0, 3))).isEqualTo(new IntegrityReport(3, 5, null, 4L, MISSING_POSITION));
        assertThat(check(List.of())).isEqualTo(new IntegrityReport(0, 5, null, 1L, MISSING_POSITION));
    }

    @Test
    void aRowAddedAfterTheHeadIsBroken() {
        LedgerHead kept = head;
        rows.add(LedgerEntry.after(kept, event("{}"), Instant.EPOCH));

        assertThat(IntegrityReport.of(LedgerHead.GENESIS, rows, 10, kept))
                .isEqualTo(new IntegrityReport(5, 5, null, 6L, BROKEN_LINK));
    }

    private IntegrityReport check(List<LedgerEntry> found) {
        return IntegrityReport.of(LedgerHead.GENESIS, found, 10, head);
    }

    private static DomainEvent event(String payload) {
        return new DomainEvent(UUID.randomUUID(), "t", "a", 1, Instant.EPOCH, "p", "c", payload);
    }
}

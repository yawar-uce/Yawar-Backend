package ec.yawar.traceability.interfaces.rest;

import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The rows of the exported file: every value quoted, and none that a spreadsheet would run as a formula. */
final class EventCsv {

    static final String HEADER = line("position", "eventId", "eventType", "aggregateId", "aggregateVersion",
            "occurredAt", "recordedAt", "producer", "correlationId", "payload", "previousHash", "hash");

    private static final String STARTS_A_FORMULA = "=+-@\t\r";

    private EventCsv() {
    }

    static String line(LedgerEntry row) {
        DomainEvent e = row.event();
        return line(row.position(), e.eventId(), e.eventType(), e.aggregateId(), e.aggregateVersion(), e.occurredAt(),
                row.recordedAt(), e.producer(), e.correlationId(), e.payload(), row.previousHash(), row.hash());
    }

    private static String line(Object... values) {
        return Stream.of(values).map(value -> cell(value.toString())).collect(Collectors.joining(",", "", "\r\n"));
    }

    private static String cell(String value) {
        boolean formula = !value.isEmpty() && STARTS_A_FORMULA.indexOf(value.charAt(0)) >= 0;
        return '"' + (formula ? "'" : "") + value.replace("\"", "\"\"") + '"';
    }
}

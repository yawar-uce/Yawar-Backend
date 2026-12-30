package ec.yawar.analytics.domain.report;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * What a report says, whatever the file type: the figures of one dashboard, the period, the dataset and when it was
 * generated. The text for people is in Spanish, as in the clients.
 */
public record ReportDocument(Dataset dataset, Period period, Instant generatedAt, List<ReportRow> rows) {

    /** Written on every page of a report of the made-up data. */
    public static final String DEMO_MARK = "DATOS FICTICIOS";

    private static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(Period.ZONE);

    public ReportDocument {
        rows = List.copyOf(rows);
    }

    public static ReportDocument of(Dashboard dashboard, Instant generatedAt) {
        return new ReportDocument(dashboard.dataset(), dashboard.period(), generatedAt, ReportRows.of(dashboard));
    }

    public String title() {
        return "Indicadores de la red de donación de sangre Yawar";
    }

    /** The period, the dataset and when it was generated, one per line. */
    public List<String> heading() {
        return List.of(
                "Período: del " + period.from() + " al " + period.to(),
                "Conjunto de datos: " + (dataset == Dataset.DEMO ? "ficticios (DEMO)" : "reales (REAL)"),
                "Generado: " + MINUTE.format(generatedAt) + " (hora de Ecuador continental)");
    }

    /** What every page must say besides its figures; null when there is nothing to warn about. */
    public String mark() {
        return dataset == Dataset.DEMO ? DEMO_MARK : null;
    }

    /** One line per figure, in the order of the rows: its name and its value. */
    public List<String> lines() {
        return rows.stream().map(row -> ReportRows.label(row) + ": " + shown(row.value())).toList();
    }

    /** As the contract names it: {@code yawar-indicadores-<from>-<to>.<extension>}. */
    public String fileName(ReportFormat format) {
        return "yawar-indicadores-" + period.from() + "-" + period.to() + "." + format.extension();
    }

    private static String shown(String value) {
        return switch (value) {
            case "" -> "sin datos";
            case "true" -> "sí";
            case "false" -> "no";
            default -> value;
        };
    }
}

package ec.yawar.analytics.domain.report;

import java.util.List;

/** The rows of a report as CSV. */
public final class Csv {

    private Csv() {
    }

    public static String of(List<ReportRow> rows) {
        return "";
    }

    static String cell(String value) {
        return value == null ? "" : value;
    }
}

package ec.yawar.analytics.domain.report;

import java.util.List;

/**
 * The rows of a report as CSV (RFC 4180): a header, one line per figure, lines ended by CR LF.
 *
 * <p>A spreadsheet runs a cell that starts with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage
 * return as a formula. Such a cell gets an apostrophe in front, so it is shown as text.
 */
public final class Csv {

    static final String HEADER = "section,indicator,bloodType,component,weekStart,value";
    private static final String END = "\r\n";

    private Csv() {
    }

    public static String of(List<ReportRow> rows) {
        StringBuilder csv = new StringBuilder(HEADER).append(END);
        for (ReportRow row : rows) {
            csv.append(cell(row.section())).append(',').append(cell(row.indicator())).append(',')
                    .append(cell(row.bloodType())).append(',').append(cell(row.component())).append(',')
                    .append(cell(row.weekStart() == null ? null : row.weekStart().toString())).append(',')
                    .append(cell(row.value())).append(END);
        }
        return csv.toString();
    }

    static String cell(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String safe = "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
        boolean quoted = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        return quoted ? '"' + safe.replace("\"", "\"\"") + '"' : safe;
    }
}

package ec.yawar.analytics.domain.report;

import java.time.LocalDate;

/**
 * One figure of a report: the same in the CSV and in the PDF, and the same as in the dashboard.
 *
 * @param section   the member of the dashboard it comes from ({@code stock}, {@code donations}, …)
 * @param indicator the figure within the section
 * @param bloodType only for the figures of the stock; otherwise null
 * @param component only for the figures of the stock; otherwise null
 * @param weekStart the Monday of the week, for the figures per week; otherwise null
 * @param value     the figure as the dashboard gives it; empty when the dashboard says null
 */
public record ReportRow(String section, String indicator, String bloodType, String component, LocalDate weekStart,
        String value) {
}

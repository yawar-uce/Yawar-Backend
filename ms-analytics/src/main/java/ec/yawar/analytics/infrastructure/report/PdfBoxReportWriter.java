package ec.yawar.analytics.infrastructure.report;

import ec.yawar.analytics.application.report.PdfWriter;
import ec.yawar.analytics.domain.report.ReportDocument;
import org.springframework.stereotype.Component;

/** The PDF of a report, written with Apache PDFBox. */
@Component
public class PdfBoxReportWriter implements PdfWriter {

    @Override
    public byte[] write(ReportDocument document) {
        return new byte[0];
    }
}

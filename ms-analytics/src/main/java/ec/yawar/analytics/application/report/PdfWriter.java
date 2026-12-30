package ec.yawar.analytics.application.report;

import ec.yawar.analytics.domain.report.ReportDocument;

/** Lays a report out as a PDF file. What the report says is decided by the document, not here. */
public interface PdfWriter {

    byte[] write(ReportDocument document);
}

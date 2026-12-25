package ec.yawar.analytics.domain.report;

/** The file types a report can be asked in. */
public enum ReportFormat {
    CSV("csv", "text/csv;charset=UTF-8"),
    PDF("pdf", "application/pdf");

    private final String extension;
    private final String contentType;

    ReportFormat(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    /** As the contract writes it in the query and at the end of the file name. */
    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }
}

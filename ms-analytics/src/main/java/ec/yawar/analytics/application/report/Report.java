package ec.yawar.analytics.application.report;

/**
 * A report ready to be downloaded.
 *
 * @param content the bytes of the file; the caller must not change them
 */
public record Report(String fileName, String contentType, byte[] content) {
}

package ec.yawar.analytics.infrastructure.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/** Reads a PDF back for the tests: the lines of text of every page. */
public final class PdfText {

    private PdfText() {
    }

    /** One list of lines per page. Fails as an assertion when the bytes are not a PDF. */
    public static List<List<String>> pages(byte[] pdf) {
        assertThat(new String(pdf, 0, Math.min(5, pdf.length), StandardCharsets.ISO_8859_1)).as("a PDF file")
                .isEqualTo("%PDF-");
        try (PDDocument document = Loader.loadPDF(pdf)) {
            List<List<String>> pages = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                pages.add(stripper.getText(document).lines().map(String::strip).filter(line -> !line.isEmpty())
                        .toList());
            }
            return pages;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

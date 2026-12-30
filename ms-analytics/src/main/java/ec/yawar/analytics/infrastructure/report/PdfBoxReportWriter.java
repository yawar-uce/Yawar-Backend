package ec.yawar.analytics.infrastructure.report;

import ec.yawar.analytics.application.report.PdfWriter;
import ec.yawar.analytics.domain.report.ReportDocument;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Component;

/**
 * The PDF of a report, written with Apache PDFBox: A4 pages with the title, the heading and the mark of the document
 * at the top of every page, one line per figure and the page number at the bottom.
 *
 * <p>It uses the standard Helvetica of every PDF reader (no font file in the image), whose encoding covers Spanish.
 * A character outside it is written as {@code ?} instead of failing: the blood type and the component come from events.
 */
@Component
public class PdfBoxReportWriter implements PdfWriter {

    private static final float MARGIN = 50;
    private static final float LEADING = 16;
    private static final float TITLE_SIZE = 14;
    private static final float TEXT_SIZE = 10;

    @Override
    public byte[] write(ReportDocument document) {
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            PDFont plain = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            List<List<String>> pages = pages(document);
            for (int index = 0; index < pages.size(); index++) {
                PDPage page = new PDPage(PDRectangle.A4);
                pdf.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                    float y = page.getMediaBox().getHeight() - MARGIN;
                    y = line(content, bold, TITLE_SIZE, y, document.title());
                    if (document.mark() != null) {
                        y = line(content, bold, TITLE_SIZE, y - 4, document.mark());
                    }
                    for (String heading : document.heading()) {
                        y = line(content, plain, TEXT_SIZE, y, heading);
                    }
                    y -= LEADING / 2;
                    for (String figure : pages.get(index)) {
                        y = line(content, plain, TEXT_SIZE, y, figure);
                    }
                    line(content, plain, TEXT_SIZE, MARGIN, "Página " + (index + 1) + " de " + pages.size());
                }
            }
            describe(pdf, document);
            pdf.save(bytes);
            return bytes.toByteArray();
        } catch (IOException impossibleInMemory) {
            throw new UncheckedIOException(impossibleInMemory);
        }
    }

    /** The lines of every page; a document without figures still has one page. */
    private static List<List<String>> pages(ReportDocument document) {
        float used = MARGIN + LEADING * (2 + document.heading().size() + (document.mark() == null ? 0 : 1.25f));
        int perPage = (int) ((PDRectangle.A4.getHeight() - used - MARGIN - LEADING) / LEADING);
        List<String> lines = document.lines();
        List<List<String>> pages = new ArrayList<>();
        for (int from = 0; from < lines.size(); from += perPage) {
            pages.add(lines.subList(from, Math.min(lines.size(), from + perPage)));
        }
        if (pages.isEmpty()) {
            pages.add(List.of());
        }
        return pages;
    }

    private static float line(PDPageContentStream content, PDFont font, float size, float y, String text)
            throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(MARGIN, y);
        content.showText(encodable(text));
        content.endText();
        return y - LEADING;
    }

    /** Printable Latin-1 is all in the encoding of the standard fonts; anything else becomes a question mark. */
    static String encodable(String text) {
        StringBuilder safe = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            safe.append(c >= 0x20 && c <= 0x7E || c >= 0xA1 && c <= 0xFF ? c : '?');
        }
        return safe.toString();
    }

    private static void describe(PDDocument pdf, ReportDocument document) {
        Calendar generated = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        generated.setTimeInMillis(document.generatedAt().toEpochMilli());
        PDDocumentInformation information = new PDDocumentInformation();
        information.setTitle(document.title());
        information.setCreator("ms-analytics");
        information.setCreationDate(generated);
        pdf.setDocumentInformation(information);
    }
}

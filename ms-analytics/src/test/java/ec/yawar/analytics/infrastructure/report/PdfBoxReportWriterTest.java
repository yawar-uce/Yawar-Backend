package ec.yawar.analytics.infrastructure.report;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Stock;
import ec.yawar.analytics.domain.report.ReportDocument;
import ec.yawar.analytics.domain.report.SomeDashboard;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PdfBoxReportWriterTest {

    private final PdfBoxReportWriter writer = new PdfBoxReportWriter();

    private static ReportDocument document(Dataset dataset) {
        return ReportDocument.of(SomeDashboard.of(dataset), SomeDashboard.GENERATED);
    }

    /** 100 blood types: 222 figures, more than a page holds. */
    private static ReportDocument longDocument(Dataset dataset) {
        return ReportDocument.of(SomeDashboard.withLevels(dataset, 100), SomeDashboard.GENERATED);
    }

    @Test
    void itSaysThePeriodTheDatasetWhenItWasGeneratedAndEveryFigure() {
        ReportDocument document = document(Dataset.REAL);

        List<List<String>> pages = PdfText.pages(writer.write(document));

        assertThat(pages).hasSize(1);
        List<String> expected = new ArrayList<>(List.of("Indicadores de la red de donación de sangre Yawar",
                "Período: del 2090-02-20 al 2090-03-04", "Conjunto de datos: reales (REAL)",
                "Generado: 2090-03-04 10:00 (hora de Ecuador continental)"));
        expected.addAll(document.lines());
        expected.add("Página 1 de 1");
        assertThat(pages.getFirst()).containsExactlyElementsOf(expected);
    }

    @Test
    void theAccentsAndTheEnyeAreWrittenAsTheyAre() {
        List<List<String>> pages = PdfText.pages(writer.write(document(Dataset.REAL)));

        assertThat(pages).hasSize(1);
        assertThat(pages.getFirst()).contains("Alertas · stock crítico: 6",
                "Campañas · algún total oculto por ser menor que 5: sí",
                "Demanda · mediana de horas hasta la entrega: 6.0", "Caducidad · tasa: sin datos");
    }

    @Test
    void aLongReportGoesOnOverSeveralPagesWithoutLosingALine() {
        ReportDocument document = longDocument(Dataset.REAL);

        List<List<String>> pages = PdfText.pages(writer.write(document));

        assertThat(pages).hasSizeGreaterThan(3);
        List<String> figures = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            List<String> page = pages.get(i);
            assertThat(page).as("page %d", i + 1).startsWith("Indicadores de la red de donación de sangre Yawar",
                    "Período: del 2090-02-20 al 2090-03-04", "Conjunto de datos: reales (REAL)",
                    "Generado: 2090-03-04 10:00 (hora de Ecuador continental)")
                    .endsWith("Página " + (i + 1) + " de " + pages.size());
            figures.addAll(page.subList(4, page.size() - 1));
        }
        assertThat(figures).hasSize(222).containsExactlyElementsOf(document.lines());
    }

    @Test
    void everyPageOfTheMadeUpDataSaysSoAndNoPageOfTheRealOnes() {
        List<List<String>> demo = PdfText.pages(writer.write(longDocument(Dataset.DEMO)));
        List<List<String>> real = PdfText.pages(writer.write(longDocument(Dataset.REAL)));

        assertThat(demo).hasSizeGreaterThan(3).allSatisfy(page -> assertThat(page).contains("DATOS FICTICIOS"));
        assertThat(demo.stream().flatMap(List::stream).filter(line -> !line.equals("DATOS FICTICIOS")
                && !line.startsWith("Página ") && !line.startsWith("Conjunto de datos: ")).toList())
                .as("the mark takes room but no figure")
                .hasSize(222 + 3 * demo.size());
        assertThat(real).isNotEmpty().allSatisfy(page -> assertThat(page).doesNotContain("DATOS FICTICIOS"));
    }

    @Test
    void aCharacterTheFontDoesNotHaveDoesNotBreakTheFile() {
        ReportDocument document = ReportDocument.of(SomeDashboard.of(Dataset.REAL,
                List.of(new Stock.Level("O\u2603NEG", "R\tBC\u0001", 4, 0))), SomeDashboard.GENERATED);

        List<List<String>> pages = PdfText.pages(writer.write(document));

        assertThat(pages).hasSize(1);
        assertThat(pages.getFirst()).contains("Existencias · disponibles · O?NEG R?BC?: 4");
    }

    @Test
    void withoutFiguresThereIsStillOnePageWithItsHeading() {
        ReportDocument document = new ReportDocument(Dataset.DEMO, document(Dataset.DEMO).period(),
                SomeDashboard.GENERATED, List.of());

        List<List<String>> pages = PdfText.pages(writer.write(document));

        assertThat(pages).hasSize(1);
        assertThat(pages.getFirst()).containsExactly("Indicadores de la red de donación de sangre Yawar",
                "DATOS FICTICIOS", "Período: del 2090-02-20 al 2090-03-04", "Conjunto de datos: ficticios (DEMO)",
                "Generado: 2090-03-04 10:00 (hora de Ecuador continental)", "Página 1 de 1");
    }
}

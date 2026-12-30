package ec.yawar.analytics.domain.report;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.indicators.Dataset;
import org.junit.jupiter.api.Test;

class ReportDocumentTest {

    private static ReportDocument document(Dataset dataset) {
        return ReportDocument.of(SomeDashboard.of(dataset), SomeDashboard.GENERATED);
    }

    @Test
    void itSaysThePeriodTheDatasetAndWhenItWasGeneratedInTheTimeOfTheNetwork() {
        ReportDocument document = document(Dataset.REAL);

        assertThat(document.title()).isEqualTo("Indicadores de la red de donación de sangre Yawar");
        assertThat(document.heading()).containsExactly(
                "Período: del 2090-02-20 al 2090-03-04",
                "Conjunto de datos: reales (REAL)",
                "Generado: 2090-03-04 10:00 (hora de Ecuador continental)");
    }

    @Test
    void onlyTheMadeUpDataCarryTheMark() {
        assertThat(document(Dataset.DEMO).mark()).isEqualTo("DATOS FICTICIOS");
        assertThat(document(Dataset.DEMO).heading()).contains("Conjunto de datos: ficticios (DEMO)");
        assertThat(document(Dataset.REAL).mark()).isNull();
    }

    @Test
    void itHasTheRowsOfTheDashboardAndOneLinePerRow() {
        ReportDocument document = document(Dataset.REAL);

        assertThat(document.rows()).isEqualTo(ReportRows.of(SomeDashboard.of(Dataset.REAL))).hasSize(26);
        assertThat(document.lines()).hasSize(26).startsWith(
                "Existencias · disponibles · A_POS PLASMA: 2",
                "Existencias · reservadas · A_POS PLASMA: 0",
                "Existencias · disponibles · O_NEG RBC: 7")
                .contains("Donaciones · semana del 2090-02-27: 3", "Demanda · mediana de horas hasta la entrega: 6.0");
    }

    @Test
    void aFigureWithoutDataSaysSoAndYesOrNoAreWords() {
        ReportDocument document = document(Dataset.REAL);

        assertThat(document.lines()).contains("Caducidad · tasa: sin datos",
                "Caducidad · unidades caducadas: 0",
                "Campañas · algún total oculto por ser menor que 5: sí");
        assertThat(new ReportDocument(Dataset.REAL, document.period(), SomeDashboard.GENERATED,
                java.util.List.of(new ReportRow("campaigns", "masked", null, null, null, "false"))).lines())
                .containsExactly("Campañas · algún total oculto por ser menor que 5: no");
    }

    @Test
    void theFileIsNamedAfterThePeriod() {
        assertThat(document(Dataset.REAL).fileName(ReportFormat.CSV))
                .isEqualTo("yawar-indicadores-2090-02-20-2090-03-04.csv");
        assertThat(document(Dataset.DEMO).fileName(ReportFormat.PDF))
                .isEqualTo("yawar-indicadores-2090-02-20-2090-03-04.pdf");
    }
}

package ec.yawar.analytics.domain.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class CsvTest {

    @Test
    void itHasAHeaderAndOneLinePerFigure() {
        String csv = Csv.of(List.of(
                new ReportRow("donations", "total", null, null, null, "37"),
                new ReportRow("stock", "available", "O_NEG", "RBC", null, "7"),
                new ReportRow("demand", "byWeek", null, null, LocalDate.parse("2090-02-20"), "11"),
                new ReportRow("expiry", "rate", null, null, null, "")));

        assertThat(csv).isEqualTo("section,indicator,bloodType,component,weekStart,value\r\n"
                + "donations,total,,,,37\r\n"
                + "stock,available,O_NEG,RBC,,7\r\n"
                + "demand,byWeek,,,2090-02-20,11\r\n"
                + "expiry,rate,,,,\r\n");
    }

    @Test
    void withoutFiguresThereIsStillTheHeader() {
        assertThat(Csv.of(List.of())).isEqualTo("section,indicator,bloodType,component,weekStart,value\r\n");
    }

    @Test
    void aCellASpreadsheetWouldRunAsAFormulaIsMadeText() {
        assertThat(Csv.cell("=1+1")).isEqualTo("'=1+1");
        assertThat(Csv.cell("+593")).isEqualTo("'+593");
        assertThat(Csv.cell("-2")).isEqualTo("'-2");
        assertThat(Csv.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(Csv.cell("\tcmd")).isEqualTo("'\tcmd");
        assertThat(Csv.cell("\rcmd")).isEqualTo("\"'\rcmd\"");
        assertThat(Csv.cell("=HYPERLINK(\"http://x\",\"y\")")).isEqualTo("\"'=HYPERLINK(\"\"http://x\"\",\"\"y\"\")\"");
        assertThat(Csv.of(List.of(new ReportRow("=cmd|' /C calc'!A0", "total", null, null, null, "1"))))
                .endsWith("\r\n'=cmd|' /C calc'!A0,total,,,,1\r\n");
    }

    @Test
    void anOrdinaryCellIsLeftAsItIsAndSeparatorsAreQuoted() {
        assertThat(Csv.cell("37")).isEqualTo("37");
        assertThat(Csv.cell("0.25")).isEqualTo("0.25");
        assertThat(Csv.cell("O_NEG")).isEqualTo("O_NEG");
        assertThat(Csv.cell("a=b")).as("only the first character matters").isEqualTo("a=b");
        assertThat(Csv.cell(null)).isEmpty();
        assertThat(Csv.cell("")).isEmpty();
        assertThat(Csv.cell("uno, dos")).isEqualTo("\"uno, dos\"");
        assertThat(Csv.cell("dice \"hola\"")).isEqualTo("\"dice \"\"hola\"\"\"");
        assertThat(Csv.cell("dos\nlíneas")).isEqualTo("\"dos\nlíneas\"");
    }
}

package ec.yawar.distribution.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PagesTest {

    @ParameterizedTest
    @CsvSource({"0, 50, 0", "1, 50, 1", "50, 50, 1", "51, 50, 2", "5, 2, 3", "3, 1, 3"})
    void thePageCountRoundsUpAndIsZeroWhenThereIsNothing(long totalItems, int size, int pages) {
        assertThat(Pages.count(totalItems, size)).isEqualTo(pages);
    }
}

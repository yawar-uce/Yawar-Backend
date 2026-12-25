package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.domain.Total;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A total between 1 and 4 could point at one person: who must not learn it gets no number. */
class TotalTest {

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void aSmallNumberIsNotGiven(int people) {
        assertThat(Total.safe(people)).isEqualTo(new Total(null, true));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 6, 100, 5000})
    void nobodyAndFiveOrMoreAreGiven(int people) {
        assertThat(Total.safe(people)).isEqualTo(new Total(people, false));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 4, 5, 100})
    void theExactNumberIsAlwaysTheNumber(int people) {
        assertThat(Total.exact(people)).isEqualTo(new Total(people, false));
    }
}

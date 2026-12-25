package ec.yawar.analytics.application.demo;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.demo.DemoDemand;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DemoDataServiceTest {

    private final List<WeeklyDemand> stored = new ArrayList<>();
    private final List<Long> seeds = new ArrayList<>();
    private final DemoDemandStore store = (demand, seed) -> {
        stored.clear();
        stored.addAll(demand);
        seeds.add(seed);
    };

    private DemoDataService at(String instant) {
        return new DemoDataService(store, () -> 7L, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    @Test
    void itStoresThreeYearsOfTheSeedUpToTheLastWholeWeek() {
        // Saturday 4 March 2090 in Guayaquil: the week of Monday 27 February is not over.
        int rows = at("2090-03-04T15:00:00Z").generate();

        assertThat(rows).isEqualTo(32 * 156);
        assertThat(stored).isEqualTo(DemoDemand.generate(7L, LocalDate.parse("2090-02-20"))).hasSize(32 * 156);
        assertThat(seeds).containsExactly(7L);
    }

    @Test
    void theWeekChangesAtMidnightOfMondayInTheNetwork() {
        // 04:59 UTC of Monday 6 March is still Sunday in Guayaquil.
        at("2090-03-06T04:59:59Z").generate();
        assertThat(stored).isNotEmpty();
        assertThat(stored.getLast().weekStart()).isEqualTo(LocalDate.parse("2090-02-20"));

        at("2090-03-06T05:00:00Z").generate();
        assertThat(stored.getLast().weekStart()).isEqualTo(LocalDate.parse("2090-02-27"));
    }
}

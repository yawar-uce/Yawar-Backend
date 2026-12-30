package ec.yawar.analytics.infrastructure.clickhouse;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.blocked;
import static ec.yawar.analytics.History.delivered;
import static ec.yawar.analytics.History.dispatched;
import static ec.yawar.analytics.History.expired;
import static ec.yawar.analytics.History.registered;
import static ec.yawar.analytics.History.released;
import static ec.yawar.analytics.History.reserved;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The stock, counted from the history in real ClickHouse. */
class StockIT extends AbstractAnalyticsIT {

    private static final Instant T0 = Instant.parse("2090-03-01T10:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2090-04-01T00:00:00Z");
    private static final String BANK = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final String OTHER_BANK = "0e3f1d5c-0000-4000-8000-000000000002";

    @Autowired IndicatorsReader indicators;

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    @Test
    void everyUnitCountsOnceInTheStateItHasNow() {
        History.write(clickHouse, NOW,
                // u1: released by logistics and never touched again.
                registered("u1", 1, at(0), BANK, EXPIRES),
                available("u1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                // u2 and u3 were reserved together; u3 went back to the stock.
                available("u2", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                available("u3", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved("rA", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, "u2", "u3"),
                released("rA", 2, at(3), "u3"),
                // u4 reached its hospital.
                available("u4", 2, at(1), OTHER_BANK, "A_POS", "PLASMA", EXPIRES),
                reserved("rB", 1, at(2), "A_POS", "PLASMA", OTHER_BANK, EXPIRES, "u4"),
                dispatched("rB", 2, at(3), "u4"),
                delivered("rB", 3, at(4), "u4"),
                // u5 was blocked while reserved.
                available("u5", 2, at(1), BANK, "B_POS", "RBC", EXPIRES),
                reserved("rC", 1, at(2), "B_POS", "RBC", BANK, EXPIRES, "u5"),
                blocked("u5", 4, at(3), BANK, "B_POS", "RBC", "rC"),
                released("rC", 2, at(3), "u5"),
                // u7 is known only by its reservation, which tells its blood type.
                reserved("rE", 1, at(2), "AB_NEG", "PLATELETS", OTHER_BANK, EXPIRES, "u7"),
                // u8 expired.
                available("u8", 2, at(1), BANK, "O_POS", "PLATELETS", at(20)),
                expired("u8", 3, at(21), BANK, "O_POS", "PLATELETS", at(20)),
                // u9 was released by one request and reserved by another.
                available("u9", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved("rF", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, "u9"),
                released("rF", 2, at(3), "u9"),
                reserved("rG", 1, at(4), "O_NEG", "RBC", BANK, EXPIRES, "u9"),
                // u10 was blocked and released again; u11 is still in quarantine; u12 is on its way.
                available("u10", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                blocked("u10", 3, at(2), BANK, "O_NEG", "RBC", null),
                available("u10", 4, at(3), BANK, "O_NEG", "RBC", EXPIRES),
                registered("u11", 1, at(0), BANK, EXPIRES),
                available("u12", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved("rH", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, "u12"),
                dispatched("rH", 2, at(3), "u12"));

        Stock stock = indicators.stock(Dataset.REAL, null, NOW);

        assertThat(stock.items()).containsExactly(
                new Stock.Level("AB_NEG", "PLATELETS", 0, 1),
                new Stock.Level("O_NEG", "RBC", 3, 2));
        assertThat(stock.unknownUnits()).isZero();
    }

    @Test
    void aUnitHeardOfOnlyInPartIsUnknownAndNeverAZero() {
        History.write(clickHouse, NOW,
                // Registered before the service began to listen: only the end of its reservation is known.
                released("r-old", 2, at(3), "old-1", "old-2"),
                available("u1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES));

        Stock stock = indicators.stock(Dataset.REAL, null, NOW);

        assertThat(stock.items()).containsExactly(new Stock.Level("O_NEG", "RBC", 1, 0));
        assertThat(stock.unknownUnits()).isEqualTo(2);
    }

    @Test
    void anAvailableUnitThatHasExpiredIsNotAvailableEvenBeforeItsExpiryEventArrives() {
        History.write(clickHouse, NOW,
                available("fresh", 2, at(1), BANK, "O_NEG", "RBC", NOW.plusSeconds(1)),
                available("stale", 2, at(1), BANK, "O_NEG", "RBC", NOW));

        assertThat(indicators.stock(Dataset.REAL, null, NOW).items())
                .containsExactly(new Stock.Level("O_NEG", "RBC", 1, 0));
        assertThat(indicators.stock(Dataset.REAL, null, NOW.plusSeconds(1)).items()).isEmpty();
    }

    @Test
    void withAPointOnlyItsUnitsAreCounted() {
        History.write(clickHouse, NOW,
                available("here-1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                available("here-2", 2, at(1), BANK, "A_POS", "RBC", EXPIRES),
                reserved("r1", 1, at(2), "A_POS", "RBC", BANK, EXPIRES, "here-2"),
                available("there", 2, at(1), OTHER_BANK, "O_NEG", "RBC", EXPIRES),
                released("r-old", 2, at(3), "old-1"));

        Stock here = indicators.stock(Dataset.REAL, UUID.fromString(BANK), NOW);

        assertThat(here.items()).containsExactly(new Stock.Level("A_POS", "RBC", 0, 1),
                new Stock.Level("O_NEG", "RBC", 1, 0));
        assertThat(here.unknownUnits()).as("a unit whose point is unknown cannot be said to be of this one").isZero();
        assertThat(indicators.stock(Dataset.REAL, null, NOW).unknownUnits()).isEqualTo(1);
    }

    @Test
    void anEventStoredTwiceCountsOnce() {
        History.Event released = available("u1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES);
        History.write(clickHouse, NOW, released);
        History.write(clickHouse, NOW.plusSeconds(5), released);
        clickHouse.execute("INSERT INTO events SELECT * FROM events", java.util.Map.of());

        assertThat(indicators.stock(Dataset.REAL, null, NOW).items())
                .containsExactly(new Stock.Level("O_NEG", "RBC", 1, 0));
    }

    @Test
    void theDemoDatasetHasNoUnits() {
        History.write(clickHouse, NOW, available("u1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES));

        assertThat(indicators.stock(Dataset.REAL, null, NOW).items()).hasSize(1);
        assertThat(indicators.stock(Dataset.DEMO, null, NOW)).isEqualTo(Stock.empty());
    }

    @Test
    void withoutClickHouseThereIsNoStockRatherThanAnEmptyOne() {
        History.write(clickHouse, NOW, available("u1", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES));
        LINE.cut();

        assertThatThrownBy(() -> indicators.stock(Dataset.REAL, null, NOW))
                .isInstanceOf(AnalyticsUnavailableException.class);

        LINE.restore();
        assertThat(indicators.stock(Dataset.REAL, null, NOW).items()).hasSize(1);
    }

    private static Instant at(int hours) {
        return T0.plusSeconds(3600L * hours);
    }
}

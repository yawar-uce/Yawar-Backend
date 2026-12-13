package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.coldchain.domain.Reading;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * YAW-244 scenario 9 (derived from RNF performance and ADR-049, "no query that probes every chunk for silent fridges"):
 * given a fridge that has been silent for 60 days, when logistics opens the list, the detail and the summary, then they
 * answer from {@code fridge_last_reading} without touching the readings hypertable. Proved with a lock: while another
 * transaction holds ACCESS EXCLUSIVE on {@code reading}, anything that reads it would wait for the 2 s lock timeout and
 * fail; the dashboard answers at once.
 */
class Yaw244Sc9AcceptanceIT extends AbstractDashboardIT {

    @Autowired DataSource dataSource;

    @Test
    void yaw244_sc9_theDashboardNeverReadsTheReadingsTable() throws Exception {
        UUID silentForTwoMonths = dashFridge("sc9");
        readingStore.insertNew(List.of(new Reading(silentForTwoMonths, Instant.now().minus(Duration.ofDays(60)), 4.0)));

        try (Connection locker = dataSource.getConnection()) {
            locker.setAutoCommit(false);
            try (var statement = locker.createStatement()) {
                statement.execute("LOCK TABLE reading IN ACCESS EXCLUSIVE MODE");
            }
            try {
                Instant start = Instant.now();
                fridgeAs(silentForTwoMonths, "logistics").andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("NO_DATA")).andExpect(jsonPath("$.silent").value(true))
                        .andExpect(jsonPath("$.lastReading.temperature").value(4.0));
                getAs("/api/v1/fridges?size=50", "logistics").andExpect(status().isOk());
                getAs("/api/v1/fridges?status=NO_DATA", "logistics").andExpect(status().isOk());
                getAs("/api/v1/fridges/summary", "logistics").andExpect(status().isOk());
                getAs("/api/v1/fridges/" + silentForTwoMonths + "/excursions", "logistics").andExpect(status().isOk());
                assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(2));
            } finally {
                locker.rollback();
            }
        }
    }
}

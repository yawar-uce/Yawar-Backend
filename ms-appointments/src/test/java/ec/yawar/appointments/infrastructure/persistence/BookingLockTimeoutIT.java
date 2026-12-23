package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.appointments.application.BusyTryAgainException;
import ec.yawar.appointments.domain.Slot;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The lock timeout of production (2 s, application.yml) instead of the 30 s the other booking tests use: a lock that
 * is not available in time must end as {@link BusyTryAgainException}, which the REST layer maps to 503 with
 * Retry-After. No sleep: the database itself gives up after its lock_timeout.
 */
@TestPropertySource(properties =
        "spring.datasource.hikari.data-source-properties.options=-c statement_timeout=5000 -c lock_timeout=2000")
class BookingLockTimeoutIT extends AbstractBookingIT {

    @Autowired DataSource dataSource;

    @Test
    void aPointLockHeldBeyondTheTwoSecondLockTimeoutBecomesBusyTryAgainAndChangesNothing() throws Exception {
        Slot slot = slot(0, 3);
        String user = donor();
        double retriesBefore = retries();

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                // A point edit or close in progress holds the row exclusively; the booking needs it FOR SHARE.
                st.execute("SELECT 1 FROM donation_point WHERE id = '" + point.getId().value() + "' FOR UPDATE");

                long started = System.nanoTime();
                assertThatThrownBy(() -> booking.book(user, slot.id(), key()))
                        .isInstanceOf(BusyTryAgainException.class)
                        .satisfies(e -> {
                            assertThat(((BusyTryAgainException) e).code()).isEqualTo("busy-try-again");
                            Throwable root = e;
                            while (root.getCause() != null) {
                                root = root.getCause();
                            }
                            assertThat(root).isInstanceOf(SQLException.class);
                            assertThat(((SQLException) root).getSQLState()).isEqualTo("55P03");
                        });
                Duration waited = Duration.ofNanos(System.nanoTime() - started);

                // It waited for the production limit (not the 30 s of the other tests), and gave up.
                assertThat(waited).isBetween(Duration.ofMillis(1900), Duration.ofSeconds(20));
            } finally {
                holder.rollback();
            }
        }

        assertThat(retries()).isEqualTo(retriesBefore); // not retried
        assertThat(booked(slot)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isZero();
    }
}

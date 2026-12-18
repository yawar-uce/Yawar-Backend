package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The 503 busy-try-again path of the three write operations over HTTP, with the production lock timeout (2 s,
 * application.yml; this class adds no property, so it uses the same context as the other API tests). A second
 * connection holds the row the operation needs, the way a point edit or another request in flight would; the database
 * itself gives up after 2 s (no sleeps in the test). The answer is 503 with Retry-After and nothing changed; after the
 * lock is released the repeated request works.
 */
class AppointmentsBusyTryAgainIT extends AbstractBookingAcceptanceIT {

    @Autowired DataSource dataSource;

    private Created point;
    private UUID today14;
    private UUID tomorrow14;

    @BeforeEach
    void aPointWithSlots() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        today14 = slotId(point, TODAY, "14:00");
        tomorrow14 = slotId(point, TODAY.plusDays(1), "14:00");
    }

    private interface Contended {
        ResultActions run() throws Exception;
    }

    /** Runs the request while another transaction holds the row, then releases it. */
    private ResultActions whileHolding(String lockSql, Contended request) throws Exception {
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute(lockSql);
                return request.run();
            } finally {
                holder.rollback();
            }
        }
    }

    private static void expectBusy(ResultActions result) throws Exception {
        expectProblem(result, 503, "busy-try-again");
        String retryAfter = result.andReturn().getResponse().getHeader("Retry-After");
        assertThat(retryAfter).isNotNull();
        assertThat(Integer.parseInt(retryAfter)).isPositive();
    }

    @Test
    void bookingWhileThePointRowIsHeldAnswers503WithRetryAfterTakesNothingAndWorksOnceItIsFree() throws Exception {
        String donor = eligibleDonor();
        String key = key();
        List<String> before = snapshot();

        // A point edit in progress holds the point row exclusively; a booking needs it for share.
        expectBusy(whileHolding("SELECT 1 FROM donation_point WHERE id = '" + point.id() + "' FOR UPDATE",
                () -> book(donor, today14, key)));

        assertThat(snapshot()).isEqualTo(before);
        assertThat(appointmentRows()).isZero();
        // The client repeats the same request, as Retry-After says: it is booked, once.
        book(donor, today14, key).andExpect(status().isCreated());
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(appointmentRows()).isEqualTo(1);
    }

    @Test
    void cancellingWhileTheAppointmentRowIsHeldAnswers503ChangesNothingAndWorksOnceItIsFree() throws Exception {
        String donor = eligibleDonor();
        UUID id = bookOk(donor, today14);
        List<String> before = snapshot();

        expectBusy(whileHolding("SELECT 1 FROM appointment WHERE id = '" + id + "' FOR UPDATE",
                () -> cancel(donor, id)));

        assertThat(snapshot()).isEqualTo(before);
        assertThat(booked(today14)).isEqualTo(1);
        cancel(donor, id).andExpect(status().isNoContent());
        assertThat(booked(today14)).isZero();
    }

    @Test
    void reschedulingWhileTheAppointmentRowIsHeldAnswers503ChangesNothingAndWorksOnceItIsFree() throws Exception {
        String donor = eligibleDonor();
        UUID id = bookOk(donor, today14);
        List<String> before = snapshot();

        expectBusy(whileHolding("SELECT 1 FROM appointment WHERE id = '" + id + "' FOR UPDATE",
                () -> reschedule(donor, id, tomorrow14, "\"0\"")));

        assertThat(snapshot()).isEqualTo(before);
        assertThat(booked(today14)).isEqualTo(1);
        assertThat(booked(tomorrow14)).isZero();
        reschedule(donor, id, tomorrow14, "\"0\"").andExpect(status().isOk());
        assertThat(booked(today14)).isZero();
        assertThat(booked(tomorrow14)).isEqualTo(1);
    }
}

package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * YAW-239 scenario 3 (HU-03, RN-01): given I am not eligible yet (minimum interval since my last donation), when I try
 * to book, then I see the date from which I can book. The eligibility projection is the one ms-donors will feed; here
 * its rows are written directly.
 */
class Yaw239Sc3AcceptanceIT extends AbstractBookingAcceptanceIT {

    /** The donor may donate again from this day. */
    private static final LocalDate NEXT = TODAY.plusDays(3);

    private Created point;

    @BeforeEach
    void aPointWithSlots() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
    }

    @Test
    void yaw239_sc3_aDonorWhoIsNotEligibleYetIsToldTheDateFromWhichSheCanBook() throws Exception {
        String donor = donorWith(false, NEXT);
        UUID tooEarly = slotId(point, TODAY.plusDays(1), "14:00");
        UUID dayBefore = slotId(point, NEXT.minusDays(1), "15:00");

        expectProblem(book(donor, tooEarly, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(NEXT.toString()));
        expectProblem(book(donor, dayBefore, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(NEXT.toString()));

        assertThat(booked(tooEarly)).isZero();
        assertThat(booked(dayBefore)).isZero();
        assertThat(appointmentRows()).isZero();
    }

    @Test
    void yaw239_sc3_bookingASlotOnTheDateGivenOrAfterItSucceeds() throws Exception {
        UUID onTheDate = slotId(point, NEXT, "14:00");
        UUID later = slotId(point, NEXT.plusDays(2), "15:00");

        String waiting = donorWith(false, NEXT);
        book(waiting, onTheDate, key()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.slotId").value(onTheDate.toString()));
        String another = donorWith(false, NEXT);
        book(another, later, key()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.slotId").value(later.toString()));

        assertThat(booked(onTheDate)).isEqualTo(1);
        assertThat(booked(later)).isEqualTo(1);
    }

    @Test
    void yaw239_sc3_aDonorDeferredWithoutADateIsRefusedWithoutOne() throws Exception {
        UUID slot = slotId(point, TODAY.plusDays(8), "14:00");

        expectProblem(book(donorWith(false, null), slot, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").doesNotExist());
        // A date that has already passed does not lift a deferral either, and is not offered as a date.
        expectProblem(book(donorWith(false, TODAY), slot, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").doesNotExist());

        assertThat(booked(slot)).isZero();
        assertThat(appointmentRows()).isZero();
    }

    @Test
    void yaw239_sc3_aCallerWhoseProfileHasNotReachedTheServiceYetIsToldToTryAgainShortly() throws Exception {
        UUID slot = slotId(point, TODAY, "14:00");
        String user = UUID.randomUUID().toString();
        String key = key();

        expectProblem(book(user, slot, key), 409, "donor-not-ready").andExpect(header().string("Retry-After", "5"));
        assertThat(booked(slot)).isZero();
        assertThat(appointmentRows()).isZero();

        // The profile arrives (the consumer of ms-donors events will insert this row): the same request now works.
        insertEligibility(user, true, null);
        book(user, slot, key).andExpect(status().isCreated());
        assertThat(booked(slot)).isEqualTo(1);
    }

    @Test
    void yaw239_sc3_movingAnAppointmentToADayBeforeTheDateGivenIsRefusedWithThatDateAndNothingMoves() throws Exception {
        String donor = eligibleDonor();
        UUID current = slotId(point, TODAY.plusDays(1), "14:00");
        UUID early = slotId(point, TODAY.plusDays(2), "14:00");
        UUID allowed = slotId(point, NEXT.plusDays(2), "14:00");
        UUID id = bookOk(donor, current);
        // A donation elsewhere made the donor wait: the projection now carries a date.
        jdbc.sql("UPDATE eligibility SET eligible = false, next_date = ?, aggregate_version = 2 WHERE user_id = ?")
                .params(NEXT.plusDays(2), donor).update();

        expectProblem(reschedule(donor, id, early, "\"0\""), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(NEXT.plusDays(2).toString()));
        assertThat(booked(current)).isEqualTo(1);
        assertThat(booked(early)).isZero();

        reschedule(donor, id, allowed, "\"0\"").andExpect(status().isOk());
        assertThat(booked(current)).isZero();
        assertThat(booked(allowed)).isEqualTo(1);
    }
}

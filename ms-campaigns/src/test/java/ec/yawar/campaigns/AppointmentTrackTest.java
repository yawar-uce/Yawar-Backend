package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.domain.AppointmentTrack;
import ec.yawar.campaigns.domain.AppointmentTrack.State;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** One appointment, followed from the events of ms-appointments: they arrive in any order, and more than once. */
class AppointmentTrackTest {

    private static final Instant BOOKED_AT = Instant.parse("2090-03-05T10:00:00Z");
    private static final Instant MOVED_AT = Instant.parse("2090-03-06T09:00:00Z");

    private static final UnaryOperator<AppointmentTrack> BOOKED = track -> track.booked(0, BOOKED_AT);
    private static final UnaryOperator<AppointmentTrack> MOVED = track -> track.booked(1, MOVED_AT);
    private static final UnaryOperator<AppointmentTrack> CANCELLED = track -> track.cancelled(2);
    private static final UnaryOperator<AppointmentTrack> DONATED = AppointmentTrack::donated;

    @Test
    void anAppointmentNobodyBookedYetIsNotLive() {
        AppointmentTrack unknown = AppointmentTrack.unknown("key");

        assertThat(unknown.live()).isFalse();
        assertThat(unknown.bookedAt()).isNull();
        assertThat(unknown.state()).isEqualTo(State.UNKNOWN);
    }

    @Test
    void aBookedAppointmentIsLiveFromItsFirstBooking() {
        for (List<UnaryOperator<AppointmentTrack>> order : orders(List.of(BOOKED, MOVED))) {
            AppointmentTrack track = after(order);

            assertThat(track.live()).isTrue();
            assertThat(track.state()).isEqualTo(State.BOOKED);
            assertThat(track.bookedAt()).as("moving it does not book it again").isEqualTo(BOOKED_AT);
        }
    }

    @Test
    void aCancelledAppointmentIsNotLiveWhateverArrivesFirst() {
        for (List<UnaryOperator<AppointmentTrack>> order : orders(List.of(BOOKED, MOVED, CANCELLED))) {
            AppointmentTrack track = after(order);

            assertThat(track.state()).isEqualTo(State.CANCELLED);
            assertThat(track.live()).isFalse();
            assertThat(track.bookedAt()).isEqualTo(BOOKED_AT);
        }
    }

    /** The two messages of a move carry the same version: the booking is the one that says where the appointment is. */
    @Test
    void forTheSameVersionTheBookingWins() {
        UnaryOperator<AppointmentTrack> leftThePlace = track -> track.cancelled(1);
        for (List<UnaryOperator<AppointmentTrack>> order : orders(List.of(BOOKED, MOVED, leftThePlace))) {
            assertThat(after(order).state()).isEqualTo(State.BOOKED);
        }
    }

    @Test
    void aDonationIsTheEndWhateverArrivesFirst() {
        for (List<UnaryOperator<AppointmentTrack>> order : orders(List.of(BOOKED, MOVED, DONATED, CANCELLED))) {
            AppointmentTrack track = after(order);

            assertThat(track.state()).isEqualTo(State.DONATED);
            assertThat(track.live()).isTrue();
            assertThat(track.bookedAt()).isEqualTo(BOOKED_AT);
        }
    }

    /** Without the booking nobody knows when it was booked, so it cannot be counted for any campaign yet. */
    @Test
    void aDonationWhoseBookingHasNotArrivedIsNotLiveYet() {
        AppointmentTrack track = after(List.of(DONATED));

        assertThat(track.state()).isEqualTo(State.DONATED);
        assertThat(track.live()).isFalse();
    }

    @Test
    void theSameEventTwiceChangesNothing() {
        for (List<UnaryOperator<AppointmentTrack>> order : orders(List.of(BOOKED, CANCELLED, BOOKED, CANCELLED))) {
            assertThat(after(order)).isEqualTo(after(List.of(BOOKED, CANCELLED)));
        }
    }

    private static AppointmentTrack after(List<UnaryOperator<AppointmentTrack>> events) {
        AppointmentTrack track = AppointmentTrack.unknown("key");
        for (UnaryOperator<AppointmentTrack> event : events) {
            track = event.apply(track);
        }
        return track;
    }

    /** Every order in which those events can arrive. */
    private static <T> List<List<T>> orders(List<T> events) {
        if (events.size() <= 1) {
            return List.of(events);
        }
        List<List<T>> all = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            List<T> rest = new ArrayList<>(events);
            T first = rest.remove(i);
            for (List<T> order : orders(rest)) {
                List<T> one = new ArrayList<>();
                one.add(first);
                one.addAll(order);
                all.add(one);
            }
        }
        return all;
    }
}

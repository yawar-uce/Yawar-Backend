package ec.yawar.notifications.domain.appointment;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.domain.message.Visit;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class AppointmentTest {

    private static final Duration DAY = Duration.ofHours(24);
    private static final Instant BOOKED_AT = Instant.parse("2027-01-01T12:00:00Z");
    private static final Visit FIRST = visit("2027-01-08T14:30:00Z");
    private static final Visit SECOND = visit("2027-01-10T15:00:00Z");
    private static final Appointment NEW = Appointment.unknown(UUID.randomUUID(), UUID.randomUUID());

    @Test
    void theReminderIsADayBefore() {
        Appointment booked = NEW.booked(0, FIRST, BOOKED_AT, DAY);

        assertThat(booked.remindAt()).isEqualTo("2027-01-07T14:30:00Z");
        assertThat(booked.active()).isTrue();
    }

    /** From before YAW-396: nine in the morning of Ecuador, the day before. */
    @Test
    void withoutTheHourItIsTheMorningBefore() {
        Visit onlyDate = new Visit(LocalDate.of(2027, 1, 8), null, null, null);

        assertThat(NEW.booked(0, onlyDate, BOOKED_AT, DAY).remindAt()).isEqualTo("2027-01-07T14:00:00Z");
        assertThat(onlyDate.begins()).as("midnight of that day in Ecuador").isEqualTo("2027-01-08T05:00:00Z");
        assertThat(FIRST.begins()).isEqualTo("2027-01-08T14:30:00Z");
    }

    @Test
    void whoBooksWithLessThanADayHasOnlyTheConfirmation() {
        assertThat(NEW.booked(0, FIRST, Instant.parse("2027-01-07T14:30:00Z"), DAY).remindAt()).isNull();
        assertThat(NEW.booked(0, FIRST, Instant.parse("2027-01-07T14:29:59Z"), DAY).remindAt()).isNotNull();
    }

    @Test
    void itIsRemindedOnceAndAgainAfterAChange() {
        Appointment reminded = NEW.booked(0, FIRST, BOOKED_AT, DAY).reminded();

        assertThat(reminded.remindAt()).isNull();
        assertThat(reminded.booked(0, FIRST, BOOKED_AT, DAY)).as("a late copy").isEqualTo(reminded);
        assertThat(reminded.booked(1, SECOND, BOOKED_AT, DAY).remindAt()).isEqualTo("2027-01-09T15:00:00Z");
    }

    /** The events have no order: whatever comes first, the end is the same. */
    @Test
    void theEndDoesNotDependOnTheOrder() {
        UnaryOperator<Appointment> booked = a -> a.booked(0, FIRST, BOOKED_AT, DAY);
        UnaryOperator<Appointment> moved = a -> a.booked(1, SECOND, BOOKED_AT, DAY);
        UnaryOperator<Appointment> cancelled = a -> a.cancelled(2);
        UnaryOperator<Appointment> donated = Appointment::donated;

        for (var history : Map.of(List.of(booked, moved), true, List.of(booked, moved, cancelled), false,
                List.of(booked, moved, donated), false).entrySet()) {
            for (List<UnaryOperator<Appointment>> order : permutations(history.getKey())) {
                Appointment end = NEW;
                for (UnaryOperator<Appointment> event : order) {
                    end = event.apply(end);
                }
                assertThat(end.active()).isEqualTo(history.getValue());
                assertThat(end.remindAt()).isEqualTo(history.getValue() ? Instant.parse("2027-01-09T15:00:00Z") : null);
                assertThat(end.visit()).isEqualTo(history.getValue() ? SECOND : null);
            }
        }
    }

    private static <T> List<List<T>> permutations(List<T> items) {
        if (items.isEmpty()) {
            return List.of(List.of());
        }
        List<List<T>> all = new ArrayList<>();
        for (T first : items) {
            List<T> rest = new ArrayList<>(items);
            rest.remove(first);
            for (List<T> tail : permutations(rest)) {
                List<T> one = new ArrayList<>(List.of(first));
                one.addAll(tail);
                all.add(one);
            }
        }
        return all;
    }

    private static Visit visit(String startsAt) {
        Instant at = Instant.parse(startsAt);
        return new Visit(LocalDate.ofInstant(at, java.time.ZoneOffset.UTC), at, "Centro Norte", "Av. Prensa 1");
    }
}

package ec.yawar.appointments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class PointScheduleTest {

    private static PointSchedule of(String opens, String closes, int slot, int capacity) {
        return new PointSchedule(DayOfWeek.TUESDAY, LocalTime.parse(opens), LocalTime.parse(closes), slot, capacity);
    }

    @Test
    void validScheduleCountsItsSlots() {
        assertThat(of("08:00", "12:00", 30, 5).slotsPerDay()).isEqualTo(8);
    }

    @Test
    void opensMustBeBeforeCloses() {
        assertThatThrownBy(() -> of("12:00", "12:00", 30, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> of("13:00", "12:00", 30, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void slotLengthMustDivideTheWindow() {
        assertThatThrownBy(() -> of("08:00", "12:00", 45, 5)).hasMessageContaining("multiple");
    }

    @Test
    void slotLengthHasAFiveMinuteFloor() {
        assertThatThrownBy(() -> of("08:00", "12:00", 0, 5)).hasMessageContaining("at least 5 minutes");
        assertThatThrownBy(() -> of("08:00", "12:00", -30, 5)).hasMessageContaining("at least 5 minutes");
        assertThatThrownBy(() -> of("08:00", "12:00", 4, 5)).hasMessageContaining("at least 5 minutes");
        assertThat(of("08:00", "09:00", 5, 5).slotsPerDay()).isEqualTo(12);
    }

    @Test
    void capacityMustBePositive() {
        assertThatThrownBy(() -> of("08:00", "12:00", 30, 0)).hasMessageContaining("capacity");
    }

    @Test
    void overlapDetectionIsPerDay() {
        PointSchedule a = of("08:00", "12:00", 30, 5);
        assertThat(a.overlaps(of("11:30", "13:30", 30, 5))).isTrue();
        assertThat(a.overlaps(of("12:00", "14:00", 30, 5))).isFalse();
        assertThat(a.overlaps(new PointSchedule(DayOfWeek.WEDNESDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30, 5)))
                .isFalse();
    }
}

package ec.yawar.appointments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SlotTest {

    private static Slot slot(int capacity, int booked) {
        return new Slot(new SlotId(UUID.randomUUID()), PointId.newId(), Instant.parse("2027-06-14T13:00:00Z"),
                capacity, booked, 0);
    }

    @Test
    void freePlacesAndFullness() {
        assertThat(slot(3, 1).free()).isEqualTo(2);
        assertThat(slot(3, 1).isFull()).isFalse();
        assertThat(slot(3, 3).isFull()).isTrue();
    }

    @Test
    void bookAndReleaseKeepTheInvariantAndBumpTheVersion() {
        Slot booked = slot(2, 1).book();

        assertThat(booked.booked()).isEqualTo(2);
        assertThat(booked.version()).isEqualTo(1);
        assertThat(booked.release().booked()).isEqualTo(1);
    }

    @Test
    void cannotBookAFullSlotNorReleaseAnEmptyOne() {
        assertThatThrownBy(() -> slot(1, 1).book()).isInstanceOf(SlotFullException.class);
        assertThatThrownBy(() -> slot(1, 0).release()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsInvalidCounts() {
        assertThatThrownBy(() -> slot(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> slot(2, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> slot(2, -1)).isInstanceOf(IllegalArgumentException.class);
    }
}

package ec.yawar.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.inventory.domain.Reservation.InvalidReservationStateException;
import ec.yawar.inventory.domain.Reservation.RejectionReason;
import ec.yawar.inventory.domain.Reservation.Status;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReservationTest {

    private static final Instant TTL = Instant.parse("2090-03-04T15:30:00Z");

    private static Reservation confirmed() {
        return Reservation.confirmed(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.O_NEG, Component.RBC, 2,
                TTL);
    }

    @Test
    void aConfirmedReservationHoldsItsUnitsUntilItsTimeToLive() {
        Reservation reservation = confirmed();

        assertThat(reservation.status()).isEqualTo(Status.CONFIRMED);
        assertThat(reservation.isExpired(TTL.minusSeconds(1))).isFalse();
        assertThat(reservation.isExpired(TTL)).isTrue();
    }

    @Test
    void confirmedGoesToReleasedOrToDispatchedAndThenDelivered() {
        assertThat(confirmed().release().status()).isEqualTo(Status.RELEASED);

        Reservation dispatched = confirmed().dispatch();
        assertThat(dispatched.status()).isEqualTo(Status.DISPATCHED);
        assertThat(dispatched.expiresAt()).isNull();
        assertThat(dispatched.isExpired(TTL.plusSeconds(3600))).isFalse();
        assertThat(dispatched.deliver().status()).isEqualTo(Status.DELIVERED);
    }

    @Test
    void everyOtherMoveIsADomainError() {
        Reservation rejected = Reservation.rejected(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.A_POS,
                Component.PLASMA, 3, RejectionReason.INSUFFICIENT_STOCK);

        assertThatThrownBy(rejected::dispatch).isInstanceOf(InvalidReservationStateException.class);
        assertThatThrownBy(rejected::release).isInstanceOf(InvalidReservationStateException.class);
        assertThatThrownBy(() -> confirmed().deliver()).isInstanceOf(InvalidReservationStateException.class);
        assertThatThrownBy(() -> confirmed().dispatch().release())
                .isInstanceOfSatisfying(InvalidReservationStateException.class, e -> {
                    assertThat(e.from()).isEqualTo(Status.DISPATCHED);
                    assertThat(e.to()).isEqualTo(Status.RELEASED);
                });
        assertThatThrownBy(() -> confirmed().release().dispatch())
                .isInstanceOf(InvalidReservationStateException.class);
    }

    @Test
    void aTombstoneIsAReleasedReservationWithoutUnits() {
        Reservation tombstone = Reservation.tombstone(UUID.randomUUID());

        assertThat(tombstone.isTombstone()).isTrue();
        assertThat(tombstone.status()).isEqualTo(Status.RELEASED);
        assertThat(tombstone.quantity()).isZero();
        assertThat(confirmed().release().isTombstone()).isFalse();
    }

    @Test
    void withVersionChangesOnlyTheVersion() {
        Reservation reservation = confirmed();

        assertThat(reservation.withVersion(4)).usingRecursiveComparison().ignoringFields("version")
                .isEqualTo(reservation);
        assertThat(reservation.withVersion(4).version()).isEqualTo(4);
    }
}

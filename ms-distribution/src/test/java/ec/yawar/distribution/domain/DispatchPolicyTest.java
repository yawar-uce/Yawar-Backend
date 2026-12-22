package ec.yawar.distribution.domain;

import static ec.yawar.distribution.domain.Priority.EMERGENCY;
import static ec.yawar.distribution.domain.Priority.ROUTINE;
import static ec.yawar.distribution.domain.Priority.URGENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Whose turn it is: EMERGENCY, URGENT, ROUTINE, then age, with one level more for every step of waiting. */
class DispatchPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-18T15:00:00Z");
    private static final DispatchPolicy POLICY = new DispatchPolicy(Duration.ofMinutes(15));

    private static DistributionRequest waiting(Priority priority, int minutes) {
        return DistributionRequest.create(UUID.randomUUID(), new HospitalCode("quito-hcam"),
                new UnitsOrder(BloodType.O_NEG, Component.RBC, 1, priority), "user",
                NOW.minus(Duration.ofMinutes(minutes)));
    }

    private static List<DistributionRequest> turns(DistributionRequest... requests) {
        List<DistributionRequest> left = new ArrayList<>(List.of(requests));
        Collections.shuffle(left);
        List<DistributionRequest> turns = new ArrayList<>();
        while (!left.isEmpty()) {
            DistributionRequest next = POLICY.next(left, NOW).orElseThrow();
            turns.add(next);
            left.remove(next);
        }
        return turns;
    }

    @Test
    void emergencyGoesBeforeUrgentAndUrgentBeforeRoutine() {
        DistributionRequest routine = waiting(ROUTINE, 9);
        DistributionRequest urgent = waiting(URGENT, 5);
        DistributionRequest emergency = waiting(EMERGENCY, 1);

        assertThat(turns(routine, urgent, emergency)).containsExactly(emergency, urgent, routine);
    }

    @Test
    void insideAPriorityTheOldestGoesFirst() {
        DistributionRequest oldest = waiting(URGENT, 12);
        DistributionRequest middle = waiting(URGENT, 7);
        DistributionRequest newest = waiting(URGENT, 2);

        assertThat(turns(newest, oldest, middle)).containsExactly(oldest, middle, newest);
    }

    @Test
    void everyStepOfWaitingIsOneLevelMoreUpToEmergency() {
        assertThat(POLICY.effective(waiting(ROUTINE, 14), NOW)).isEqualTo(ROUTINE);
        assertThat(POLICY.effective(waiting(ROUTINE, 15), NOW)).isEqualTo(URGENT);
        assertThat(POLICY.effective(waiting(ROUTINE, 30), NOW)).isEqualTo(EMERGENCY);
        assertThat(POLICY.effective(waiting(URGENT, 15), NOW)).isEqualTo(EMERGENCY);
        assertThat(POLICY.effective(waiting(EMERGENCY, 600), NOW)).isEqualTo(EMERGENCY);
        // A clock behind the one that created it must not lower it.
        assertThat(POLICY.effective(waiting(URGENT, -1), NOW)).isEqualTo(URGENT);
    }

    @Test
    void aRoutineThatWaitedLongEnoughGoesBeforeNewerOnesOfAHigherPriority() {
        DistributionRequest old = waiting(ROUTINE, 31);
        DistributionRequest urgent = waiting(URGENT, 1);
        DistributionRequest emergency = waiting(EMERGENCY, 1);

        assertThat(turns(urgent, emergency, old)).containsExactly(old, emergency, urgent);
    }

    @Test
    void withNobodyWaitingThereIsNoTurn() {
        assertThat(POLICY.next(List.of(), NOW)).isEmpty();
    }

    @Test
    void theStepMustBePositive() {
        assertThatThrownBy(() -> new DispatchPolicy(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }
}

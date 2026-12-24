package ec.yawar.notifications.domain.recipient;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class RecipientTest {

    private static final UUID DONOR = UUID.randomUUID();
    private static final UnaryOperator<Recipient> REGISTERED = r -> r.withCommunications(false, 0);
    private static final UnaryOperator<Recipient> FIRST_PHOTO = r -> r.withEligibility("user-1", true, 0);
    private static final UnaryOperator<Recipient> GRANTED = r -> r.withCommunications(true, 2);
    private static final UnaryOperator<Recipient> DONATED = r -> r.withEligibility("user-1", false, 3);
    private static final UnaryOperator<Recipient> ERASED = Recipient::erase;

    @Test
    void aDonorNobodyToldUsAboutHasNoConsentAndNoUser() {
        assertThat(Recipient.unknown(DONOR)).isEqualTo(new Recipient(DONOR, null, false, -1, null, -1, false));
    }

    @Test
    void anyOrderAndAnyRepetitionEndInTheSameState() {
        Recipient expected = new Recipient(DONOR, "user-1", true, 2, false, 3, false);

        for (List<UnaryOperator<Recipient>> order : permutations(List.of(REGISTERED, FIRST_PHOTO, GRANTED, DONATED))) {
            assertThat(apply(order)).isEqualTo(expected);
            List<UnaryOperator<Recipient>> twice = new ArrayList<>(order);
            twice.addAll(order);
            assertThat(apply(twice)).isEqualTo(expected);
        }
    }

    @Test
    void anErasedDonorKeepsNothingAndNoLateEventBringsItBack() {
        for (List<UnaryOperator<Recipient>> order : permutations(
                List.of(REGISTERED, FIRST_PHOTO, GRANTED, DONATED, ERASED))) {
            assertThat(apply(order)).isEqualTo(new Recipient(DONOR, null, false, -1, null, -1, true));
        }
    }

    @Test
    void theAnonymizedSnapshotTakesTheUserAway() {
        assertThat(apply(List.of(FIRST_PHOTO, r -> r.withEligibility(null, false, 9))).userId()).isNull();
    }

    private static Recipient apply(List<UnaryOperator<Recipient>> changes) {
        Recipient r = Recipient.unknown(DONOR);
        for (UnaryOperator<Recipient> change : changes) {
            r = change.apply(r);
        }
        return r;
    }

    private static <T> List<List<T>> permutations(List<T> items) {
        if (items.isEmpty()) {
            return List.of(List.of());
        }
        List<List<T>> all = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            List<T> rest = new ArrayList<>(items);
            T first = rest.remove(i);
            for (List<T> tail : permutations(rest)) {
                List<T> one = new ArrayList<>(List.of(first));
                one.addAll(tail);
                all.add(one);
            }
        }
        return all;
    }
}

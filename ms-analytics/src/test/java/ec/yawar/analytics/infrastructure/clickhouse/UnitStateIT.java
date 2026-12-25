package ec.yawar.analytics.infrastructure.clickhouse;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.blocked;
import static ec.yawar.analytics.History.delivered;
import static ec.yawar.analytics.History.discarded;
import static ec.yawar.analytics.History.dispatched;
import static ec.yawar.analytics.History.registered;
import static ec.yawar.analytics.History.released;
import static ec.yawar.analytics.History.reserved;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.History.Event;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The state of a unit does not depend on the order in which its events arrive. The events of a reservation carry the
 * version of the reservation, not the one of the unit: each story is stored in EVERY order and must end the same.
 */
class UnitStateIT extends AbstractAnalyticsIT {

    private static final Instant T0 = Instant.parse("2090-03-01T10:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2090-04-01T00:00:00Z");
    private static final String BANK = "bank-1";

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    @Test
    void aDeliveredUnitIsDeliveredInEveryOrderOfArrival() {
        int orders = storeInEveryOrder("delivered", unit -> List.of(
                registered(unit, 1, at(0), BANK, EXPIRES),
                available(unit, 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved(unit + "-r", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, unit),
                dispatched(unit + "-r", 2, at(3), unit),
                delivered(unit + "-r", 3, at(4), unit)));

        assertThat(orders).isEqualTo(120);
        assertThat(states()).hasSize(120).containsOnly(Map.entry("DELIVERED", 120L));
    }

    @Test
    void aUnitTakenFromAReservationAndReservedAgainIsReservedInEveryOrderOfArrival() {
        int orders = storeInEveryOrder("again", unit -> List.of(
                available(unit, 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved(unit + "-r1", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, unit),
                blocked(unit, 3, at(3), BANK, "O_NEG", "RBC", unit + "-r1"),
                released(unit + "-r1", 2, at(3), unit),
                available(unit, 4, at(4), BANK, "O_NEG", "RBC", EXPIRES),
                reserved(unit + "-r2", 1, at(5), "O_NEG", "RBC", BANK, EXPIRES, unit)));

        assertThat(orders).isEqualTo(720);
        assertThat(states()).containsOnly(Map.entry("RESERVED", 720L));
    }

    @Test
    void aUnitDiscardedWhileReservedIsDiscardedInEveryOrderOfArrival() {
        storeInEveryOrder("discarded", unit -> List.of(
                available(unit, 2, at(1), BANK, "A_POS", "PLASMA", EXPIRES),
                reserved(unit + "-r1", 1, at(2), "A_POS", "PLASMA", BANK, EXPIRES, unit),
                released(unit + "-r1", 2, at(3), unit),
                reserved(unit + "-r2", 1, at(4), "A_POS", "PLASMA", BANK, EXPIRES, unit),
                discarded(unit, 3, at(5), BANK, "A_POS", "PLASMA", unit + "-r2"),
                released(unit + "-r2", 2, at(5), unit)));

        assertThat(states()).containsOnly(Map.entry("DISCARDED", 720L));
    }

    @Test
    void theHighestVersionOfTheUnitWinsEvenWhenItsClockWentBack() {
        History.write(clickHouse, NOW,
                blocked("skewed", 3, at(9), BANK, "O_NEG", "RBC", null),
                available("skewed", 4, at(2), BANK, "O_NEG", "RBC", EXPIRES));

        assertThat(states()).containsOnly(Map.entry("AVAILABLE", 1L));
    }

    @Test
    void theHighestVersionOfTheReservationWinsEvenWhenItsClockWentBack() {
        History.write(clickHouse, NOW,
                available("skewed", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                released("skewed-r", 2, at(2), "skewed"),
                reserved("skewed-r", 1, at(9), "O_NEG", "RBC", BANK, EXPIRES, "skewed"));

        assertThat(states()).containsOnly(Map.entry("AVAILABLE", 1L));
    }

    @Test
    void aUnitBlockedAfterItsReservationIsBlockedEvenBeforeTheReleaseArrives() {
        History.write(clickHouse, NOW,
                available("taken", 2, at(1), BANK, "O_NEG", "RBC", EXPIRES),
                reserved("taken-r", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, "taken"),
                blocked("taken", 3, at(3), BANK, "O_NEG", "RBC", "taken-r"));

        assertThat(states()).containsOnly(Map.entry("BLOCKED", 1L));
    }

    @Test
    void aReservationThatHappensAtTheSameInstantAsTheOwnEventOfTheUnitHoldsIt() {
        History.write(clickHouse, NOW,
                available("tie", 2, at(2), BANK, "O_NEG", "RBC", EXPIRES),
                reserved("tie-r", 1, at(2), "O_NEG", "RBC", BANK, EXPIRES, "tie"));

        assertThat(states()).containsOnly(Map.entry("RESERVED", 1L));
    }

    private static Instant at(int hours) {
        return T0.plusSeconds(3600L * hours);
    }

    /** Stores the story once per order of its events, each time for a unit of its own. Returns how many orders. */
    private int storeInEveryOrder(String name, Function<String, List<Event>> story) {
        int size = story.apply("x").size();
        List<Event> all = new ArrayList<>();
        int orders = 0;
        for (List<Integer> order : permutations(size)) {
            List<Event> events = story.apply(name + "-" + orders++);
            order.forEach(index -> all.add(events.get(index)));
        }
        History.write(clickHouse, NOW, all);
        return orders;
    }

    private static List<List<Integer>> permutations(int size) {
        List<List<Integer>> all = new ArrayList<>();
        permute(new ArrayList<>(), size, all);
        return all;
    }

    private static void permute(List<Integer> chosen, int size, List<List<Integer>> all) {
        if (chosen.size() == size) {
            all.add(List.copyOf(chosen));
            return;
        }
        for (int i = 0; i < size; i++) {
            if (!chosen.contains(i)) {
                chosen.add(i);
                permute(chosen, size, all);
                chosen.remove(chosen.size() - 1);
            }
        }
    }

    /** How many units are in each state. */
    private Map<String, Long> states() {
        Map<String, Long> states = new TreeMap<>();
        for (JsonNode row : clickHouse.query(UnitsSql.UNITS + "SELECT state, count() AS n FROM units GROUP BY state",
                Map.of())) {
            states.put(row.get("state").asString(), row.get("n").asLong());
        }
        return states;
    }
}

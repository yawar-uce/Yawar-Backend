package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.ExcursionRule.OpenExcursion;
import ec.yawar.coldchain.domain.ExcursionRule.Sample;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Outbound port: the stored readings of a window against each fridge, and the excursion rows. */
public interface ExcursionStore {

    /** Which readings of which fridge to look at: those from {@code since} to {@code until}, both included. */
    record Window(UUID fridgeId, Instant since, Instant until) {
    }

    /**
     * A registered fridge, its range, its open excursion if any, its readings of the window, oldest first, and whether
     * it is a fridge of a demonstration.
     */
    record FridgeState(UUID fridgeId, String label, UUID locationId, double rangeMin, double rangeMax,
            Optional<OpenExcursion> open, List<Sample> samples, boolean demo) {

        /** A real fridge. */
        public FridgeState(UUID fridgeId, String label, UUID locationId, double rangeMin, double rangeMax,
                Optional<OpenExcursion> open, List<Sample> samples) {
            this(fridgeId, label, locationId, rangeMin, rangeMax, open, samples, false);
        }
    }

    /** An excursion that was just closed: its start and the extremes measured while it lasted. */
    record Closed(UUID id, Instant startedAt, Instant endedAt, boolean exceededAllowedTime, Double minTemperature,
            Double maxTemperature) {
    }

    /** An open excursion that was just marked as having exceeded the allowed time. */
    record Exceeded(UUID id, Instant startedAt) {
    }

    /** The state of each of these fridges; unregistered ids and fridges without readings in the window are left out. */
    List<FridgeState> states(Collection<Window> windows);

    /**
     * Opens the excursion unless the fridge already has an open one or an excursion that ended after {@code startedAt}
     * (the same run seen again). The partial unique index on the open ones decides between concurrent callers: exactly
     * one gets {@code true}.
     */
    boolean open(UUID id, UUID fridgeId, Instant startedAt);

    /**
     * Marks the open excursion of the fridge as having exceeded the allowed time, if it started at or before
     * {@code at} and was not marked yet. Of any number of concurrent callers exactly one gets the result.
     */
    Optional<Exceeded> markExceeded(UUID fridgeId, Instant at);

    /**
     * Closes the open excursion of the fridge if it started before {@code endedAt}. Of any number of concurrent
     * callers exactly one gets the result.
     */
    Optional<Closed> close(UUID fridgeId, Instant endedAt);
}

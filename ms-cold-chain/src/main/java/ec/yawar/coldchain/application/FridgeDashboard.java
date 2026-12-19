package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.ExcursionStatus;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.FridgeStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Outbound port of the dashboard (YAW-244): read models derived by the database. The status of a fridge is computed in
 * SQL from its last reading and its open excursion, never in memory, so a page, a filter on the status and the counts
 * of the summary all use the same rule.
 */
public interface FridgeDashboard {

    /** A page of fridges, by label, optionally only those with the given status. */
    FridgePage list(FridgeStatus status, int page, int size, Freshness freshness);

    Optional<FridgeSummary> find(UUID id, Freshness freshness);

    Overview overview(Freshness freshness);

    /**
     * The excursions of one fridge that started in {@code [from, to)}, newest first, optionally only with one status.
     * Index-backed ({@code ix_excursion_fridge_started}); it never reads the readings.
     */
    ExcursionPage excursions(UUID fridgeId, ExcursionStatus status, Instant from, Instant to, int page, int size,
            Instant now);

    /**
     * The moment the dashboard is asked and how old the last reading may be to count as "reporting": a fridge is silent
     * when its last reading is older than {@code staleAfter}. The age limit itself is still fresh.
     */
    record Freshness(Instant now, Duration staleAfter) {

        public Instant staleBefore() {
            return now.minus(staleAfter);
        }
    }

    record LastReading(Instant measuredAt, double temperature) {
    }

    /** The excursion that is open; {@code durationSeconds} is how long it has lasted at the time of the query. */
    record OpenExcursion(UUID id, Instant startedAt, boolean exceededAllowedTime, Instant exceededAt,
            long durationSeconds) {
    }

    /**
     * @param silent true when there is no reading or the last one is older than the staleness limit (also when the
     *               status is {@code EXCURSION} because an excursion stays open while the sensor is silent)
     */
    record FridgeSummary(Fridge fridge, Instant createdAt, FridgeStatus status, boolean silent, LastReading lastReading,
            OpenExcursion openExcursion) {
    }

    /**
     * @param demo            the flag of its fridge: true when it is of a demonstration (YAW-333)
     * @param endedAt         null while it is open
     * @param exceededAt      when it exceeded the allowed time (units quarantined), null while it has not
     * @param durationSeconds from the start to the end, or to the time of the query while it is open
     */
    record ExcursionItem(UUID id, ExcursionStatus status, Instant startedAt, Instant endedAt,
            boolean exceededAllowedTime, Instant exceededAt, long durationSeconds, boolean demo) {
    }

    record ExcursionPage(List<ExcursionItem> items, int page, int size, long total) {
    }

    record FridgePage(List<FridgeSummary> items, int page, int size, long total) {
    }

    /**
     * Counts of the whole fleet at one instant (one statement, so they add up).
     *
     * @param startedLast24h excursions, open or closed, that started in the 24 hours before {@code generatedAt}
     */
    record Overview(Instant generatedAt, long fridges, long inRange, long excursion, long noData, long silent,
            long openExcursions, long openExceededAllowedTime, long startedLast24h) {
    }
}

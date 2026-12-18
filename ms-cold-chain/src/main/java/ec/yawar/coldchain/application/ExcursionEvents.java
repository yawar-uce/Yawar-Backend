package ec.yawar.coldchain.application;

import java.time.Instant;
import java.util.UUID;

/**
 * The events about excursions. All go through the transactional outbox in the transaction of the readings that caused
 * them, and carry identifiers and measurements only (LOPDP): no names, no contact data.
 *
 * <p>{@code detectedAt} is when this service recorded the transition (its clock) and {@code detectedLate} says that
 * the reading that caused it was older than {@code yawar.coldchain.excursion.late-after} at that moment, because the
 * ingestion lagged or a backlog was replayed. A late event is still published: consumers use the flag to word or
 * suppress an <em>alert</em>, never to skip a quarantine.
 *
 * <p>{@code demo} is the flag of the fridge (YAW-296): true when the fridge was registered for a demonstration and its
 * sensor is the simulator. The event is the same and consumers act on it the same way; the flag lets them show that
 * what followed (an alert, a quarantine, an audit record) was a demonstration.
 */
public interface ExcursionEvents {

    /** Payload of {@code coldchain.excursion.started} (ExcursionStarted): the alert, RF-29, HU-14. */
    record Started(UUID excursionId, UUID fridgeId, String label, UUID locationId, Instant startedAt,
            double temperature, double rangeMin, double rangeMax, Instant detectedAt, boolean detectedLate,
            boolean demo) {
    }

    /**
     * Payload of {@code coldchain.excursion.detected} (TemperatureExcursionDetected): the excursion exceeded the
     * allowed time, RF-30, HU-15, the trigger of the quarantine.
     */
    record Detected(UUID excursionId, UUID fridgeId, String label, UUID locationId, Instant startedAt,
            Instant exceededAt, long allowedSeconds, double temperature, double rangeMin, double rangeMax,
            Instant detectedAt, boolean detectedLate, boolean demo) {
    }

    /** Payload of {@code coldchain.excursion.closed} (ExcursionClosed). */
    record Closed(UUID excursionId, UUID fridgeId, String label, UUID locationId, Instant startedAt, Instant endedAt,
            long durationSeconds, boolean exceededAllowedTime, Double minTemperature, Double maxTemperature,
            boolean demo) {
    }

    void started(Started event);

    void detected(Detected event);

    void closed(Closed event);
}

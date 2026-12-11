package ec.yawar.coldchain.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * One temperature measurement. The natural key is {@code (fridgeId, measuredAt)} (sensor and fridge are 1:1, ADR-049),
 * which is what makes the pipeline idempotent: the same measurement delivered twice is the same reading. The time is
 * the sensor's own and is kept at microsecond precision, the precision of the database column, so the key means the
 * same in the payload and in the table.
 *
 * @param fridgeId    the fridge, which is also the sensor
 * @param measuredAt  when the sensor measured
 * @param temperature degrees Celsius
 */
public record Reading(UUID fridgeId, Instant measuredAt, double temperature) {

    public Reading {
        Objects.requireNonNull(fridgeId, "fridgeId");
        Objects.requireNonNull(measuredAt, "measuredAt");
        measuredAt = measuredAt.truncatedTo(ChronoUnit.MICROS);
    }
}

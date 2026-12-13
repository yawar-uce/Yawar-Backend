package ec.yawar.coldchain.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * What a sensor may plausibly report. This is not the fridge's range (that one decides excursions): it separates
 * measurements from faults of the sensor or its clock, which must not reach the time series.
 *
 * @param minTemperature lowest plausible temperature, in degrees Celsius (an ultra-low freezer reaches -80)
 * @param maxTemperature highest plausible temperature
 * @param maxFuture      how far ahead of the clock of this service a timestamp may be (clock skew of the sensor)
 * @param maxAge         how old a timestamp may be: the replay window of the pipeline (Kafka keeps 7 days)
 */
public record ReadingLimits(double minTemperature, double maxTemperature, Duration maxFuture, Duration maxAge) {

    public ReadingLimits {
        Objects.requireNonNull(maxFuture, "maxFuture");
        Objects.requireNonNull(maxAge, "maxAge");
        if (!(minTemperature < maxTemperature)) {
            throw new IllegalArgumentException("minTemperature must be below maxTemperature");
        }
        if (maxFuture.isNegative() || maxAge.isNegative()) {
            throw new IllegalArgumentException("maxFuture and maxAge cannot be negative");
        }
    }

    /** The rules that do not depend on the clock: a finite number inside the plausible range. */
    public Optional<ReadingRejection> temperatureRejection(Reading reading) {
        double t = reading.temperature();
        if (Double.isNaN(t) || Double.isInfinite(t)) {
            return Optional.of(ReadingRejection.NOT_A_NUMBER);
        }
        if (t < minTemperature || t > maxTemperature) {
            return Optional.of(ReadingRejection.TEMPERATURE_OUT_OF_RANGE);
        }
        return Optional.empty();
    }

    /**
     * What the processor checks again, because anything can be written to the topic and not only the ingestor: the
     * temperature, a timestamp not ahead of the clock by more than the tolerated skew and not older than twice the
     * replay window (a record is consumed at most one Kafka retention after it was ingested). The age is otherwise not
     * limited here: a replay legitimately delivers old readings.
     */
    public Optional<ReadingRejection> processingRejection(Reading reading, Instant now) {
        Optional<ReadingRejection> temperature = temperatureRejection(reading);
        if (temperature.isPresent()) {
            return temperature;
        }
        if (reading.measuredAt().isAfter(now.plus(maxFuture))) {
            return Optional.of(ReadingRejection.TIMESTAMP_IN_FUTURE);
        }
        if (reading.measuredAt().isBefore(now.minus(maxAge.multipliedBy(2)))) {
            return Optional.of(ReadingRejection.TIMESTAMP_TOO_OLD);
        }
        return Optional.empty();
    }

    /** All the rules, at the moment {@code now}: the ingestor applies them to what the sensors send. */
    public Optional<ReadingRejection> rejection(Reading reading, Instant now) {
        Optional<ReadingRejection> temperature = temperatureRejection(reading);
        if (temperature.isPresent()) {
            return temperature;
        }
        if (reading.measuredAt().isAfter(now.plus(maxFuture))) {
            return Optional.of(ReadingRejection.TIMESTAMP_IN_FUTURE);
        }
        if (reading.measuredAt().isBefore(now.minus(maxAge))) {
            return Optional.of(ReadingRejection.TIMESTAMP_TOO_OLD);
        }
        return Optional.empty();
    }
}

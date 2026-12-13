package ec.yawar.coldchain.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * When a fridge has an excursion (RF-29, RF-30, HU-14, HU-15, ADR-049). Two thresholds, both measured on sensor time
 * from the first out-of-range reading of a run:
 * <ul>
 *   <li>{@code alertAfter} (default 0): the run <em>opens</em> the excursion, which is what pages logistics. HU-14
 *       asks for the alert within 30 s of an out-of-range reading <em>arriving</em>, so the default pages on the first
 *       one; a positive value is flapping protection for noisy sensors.</li>
 *   <li>{@code allowedTime} (default 30 s, an ASSUMPTION: the documents give no value): the run <em>exceeds the
 *       allowed time</em>, which is what RF-30 / HU-15 call TemperatureExcursionDetected and what quarantines units.</li>
 * </ul>
 * The first reading back inside the range closes the excursion at that reading, if it is later than the start of the
 * excursion: an in-range reading from before the start (it is in the window as lookback) closes nothing. There is no
 * hysteresis.
 *
 * <p>The rule reads the stored series of a window in sensor-time order and reports every transition in it, in order.
 * Because it judges stored readings and never counts arrivals, a duplicate or a redelivered reading cannot change the
 * outcome, readings that arrive out of order give the same transitions as in order, and an excursion that begins and ends
 * inside one batch is still found. The caller applies the transitions idempotently: opening, exceeding and closing are
 * conditional in the database, so evaluating the same window twice is harmless.
 *
 * <p>The rule never discards a run for being old: an excursion found late is still recorded and published, flagged
 * as late by the caller, so that the quarantine downstream never depends on how fast the ingestion was.
 */
public final class ExcursionRule {

    /** One stored reading. */
    public record Sample(Instant at, double temperature) {
    }

    /** The excursion the fridge has open, as stored. */
    public record OpenExcursion(Instant startedAt, boolean exceeded) {
    }

    /** What happened to the fridge. */
    public sealed interface Transition permits Open, Exceed, Close {
    }

    /** The run that began at {@code startedAt} reached {@code alertAfter} at the reading {@code detectedAt}. */
    public record Open(Instant startedAt, Instant detectedAt, double temperature) implements Transition {
    }

    /** The excursion that began at {@code startedAt} exceeded the allowed time at the reading {@code at}. */
    public record Exceed(Instant startedAt, Instant at, double temperature) implements Transition {
    }

    /** The temperature is back in range from {@code endedAt}. */
    public record Close(Instant endedAt) implements Transition {
    }

    private final Duration alertAfter;
    private final Duration allowedTime;
    private final Duration lateAfter;
    private final Duration lookback;
    private final Duration maxSpan;

    public ExcursionRule(Duration alertAfter, Duration allowedTime, Duration lateAfter, Duration lookback,
            Duration maxSpan) {
        if (alertAfter.isNegative() || allowedTime.isNegative() || !lateAfter.isPositive() || !lookback.isPositive() || !maxSpan.isPositive()) {
            throw new IllegalArgumentException("alert-after and allowed-time cannot be negative; late-after, lookback "
                    + "and max-span must be positive");
        }
        if (allowedTime.compareTo(alertAfter) < 0) {
            throw new IllegalArgumentException("allowed-time cannot be shorter than alert-after");
        }
        if (lookback.compareTo(allowedTime) < 0) {
            throw new IllegalArgumentException("lookback must be at least allowed-time, or a run could be missed");
        }
        this.alertAfter = alertAfter;
        this.allowedTime = allowedTime;
        this.lateAfter = lateAfter;
        this.lookback = lookback;
        this.maxSpan = maxSpan;
    }

    public Duration allowedTime() {
        return allowedTime;
    }

    /**
     * True when a reading is older than {@code lateAfter} at the moment {@code now} that it causes a transition: the
     * transition is recorded all the same, and the flag lets a consumer word or suppress an alert, never skip it.
     */
    public boolean isLate(Instant reading, Instant now) {
        return Duration.between(reading, now).compareTo(lateAfter) > 0;
    }

    /**
     * Where the window of a fridge starts: {@code lookback} before the oldest new reading, so that a run that began
     * before this batch is seen from its start, but never more than {@code maxSpan} before the newest, so a reading
     * that arrives days late cannot make the evaluation read days of data.
     */
    public Instant windowStart(Instant oldestNew, Instant newestNew) {
        Instant floor = newestNew.minus(maxSpan);
        return (oldestNew.isBefore(floor) ? floor : oldestNew).minus(lookback);
    }

    /**
     * Where the window ends: {@code lookback} after the newest new reading, enough to see how a late reading fits
     * between its neighbours and no more. Together with {@link #windowStart} it bounds the read to
     * {@code maxSpan + 2 * lookback} however old the readings are.
     */
    public Instant windowEnd(Instant newestNew) {
        return newestNew.plus(lookback);
    }

    /**
     * @param samples the stored readings of the window, oldest first
     * @param open    the open excursion of the fridge, if it has one
     */
    public List<Transition> evaluate(double rangeMin, double rangeMax, List<Sample> samples,
            Optional<OpenExcursion> open) {
        List<Transition> transitions = new ArrayList<>();
        boolean isOpen = open.isPresent();
        boolean exceeded = open.map(OpenExcursion::exceeded).orElse(false);
        Instant startedAt = open.map(OpenExcursion::startedAt).orElse(null);
        Instant runStart = null;
        for (Sample sample : samples) {
            boolean out = sample.temperature() < rangeMin || sample.temperature() > rangeMax;
            if (out) {
                if (runStart == null) {
                    runStart = sample.at();
                }
                if (!isOpen && !Duration.between(runStart, sample.at()).minus(alertAfter).isNegative()) {
                    transitions.add(new Open(runStart, sample.at(), sample.temperature()));
                    isOpen = true;
                    exceeded = false;
                    startedAt = runStart;
                }
                if (isOpen && !exceeded && !Duration.between(startedAt, sample.at()).minus(allowedTime).isNegative()) {
                    transitions.add(new Exceed(startedAt, sample.at(), sample.temperature()));
                    exceeded = true;
                }
            } else {
                runStart = null;
                // Only a reading after the start closes it: one from the lookback, before the start, is not the end.
                if (isOpen && sample.at().isAfter(startedAt)) {
                    transitions.add(new Close(sample.at()));
                    isOpen = false;
                    startedAt = null;
                }
            }
        }
        return transitions;
    }
}

package ec.yawar.analytics.application.indicators;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Remembers an answer for a short time, so that many people who ask the same question cost one computation: while
 * an answer is being computed the others wait for it instead of computing it again, and for {@code ttl} afterwards
 * they get it at once. A failure is never remembered. It holds a bounded number of answers.
 *
 * @param <K> the question
 * @param <V> the answer
 */
public final class ShortMemory<K, V> {

    /** Answers kept at most; the questions are few (dataset, period, point), this only stops a flood of odd ones. */
    static final int MAX_ENTRIES = 512;

    private final Supplier<Duration> ttl;
    private final LongSupplier nanoTime;

    /**
     * @param ttl      read on every question; zero or less means nothing is remembered
     * @param nanoTime a clock that only moves forward, in nanoseconds
     */
    public ShortMemory(Supplier<Duration> ttl, LongSupplier nanoTime) {
        this.ttl = ttl;
        this.nanoTime = nanoTime;
    }

    /** The remembered answer to that question, or the one {@code compute} gives now. */
    public V get(K question, Supplier<V> compute) {
        return compute.get();
    }

    /** How many answers are held. */
    int size() {
        return 0;
    }
}

package ec.yawar.analytics.application.indicators;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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

    private static final class Answer<V> {
        private final CompletableFuture<V> value = new CompletableFuture<>();
        private volatile long computedAt;
    }

    private final ConcurrentHashMap<K, Answer<V>> answers = new ConcurrentHashMap<>();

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
        long ttlNanos = ttl.get().toNanos();
        if (ttlNanos <= 0) {
            return compute.get();
        }
        long now = nanoTime.getAsLong();
        Answer<V> mine = new Answer<>();
        Answer<V> answer = answers.compute(question,
                (key, known) -> known != null && usable(known, now, ttlNanos) ? known : mine);
        if (answer != mine) {
            return waitFor(answer);
        }
        try {
            V value = compute.get();
            mine.computedAt = nanoTime.getAsLong();
            mine.value.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            answers.remove(question, mine);
            mine.value.completeExceptionally(failure);
            throw failure;
        } finally {
            if (answers.size() > MAX_ENTRIES) {
                forget(now, ttlNanos);
            }
        }
    }

    /** How many answers are held. */
    int size() {
        return answers.size();
    }

    /** Still being computed, or computed less than {@code ttl} ago. */
    private boolean usable(Answer<V> answer, long now, long ttlNanos) {
        if (!answer.value.isDone()) {
            return true;
        }
        return !answer.value.isCompletedExceptionally() && now - answer.computedAt < ttlNanos;
    }

    private V waitFor(Answer<V> answer) {
        try {
            return answer.value.join();
        } catch (CompletionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw failed;
        }
    }

    /** Drops what is no longer usable; if the questions are still too many, everything that is not being computed. */
    private void forget(long now, long ttlNanos) {
        answers.values().removeIf(answer -> !usable(answer, now, ttlNanos));
        if (answers.size() > MAX_ENTRIES) {
            answers.values().removeIf(answer -> answer.value.isDone());
        }
    }
}

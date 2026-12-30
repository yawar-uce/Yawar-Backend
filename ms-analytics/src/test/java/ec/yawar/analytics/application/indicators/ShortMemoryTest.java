package ec.yawar.analytics.application.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Time is a counter the test moves: nothing here waits for the clock. */
class ShortMemoryTest {

    private final AtomicLong nanos = new AtomicLong(1_000);
    private final AtomicReference<Duration> ttl = new AtomicReference<>(Duration.ofSeconds(5));
    private final AtomicInteger computations = new AtomicInteger();
    private final ShortMemory<String, String> memory = new ShortMemory<>(ttl::get, nanos::get);

    private String answer(String question) {
        return memory.get(question, () -> question + "#" + computations.incrementAndGet());
    }

    private void after(Duration time) {
        nanos.addAndGet(time.toNanos());
    }

    @Test
    void theSameQuestionGetsTheSameAnswerWithoutComputingItAgain() {
        String first = answer("stock");
        after(Duration.ofMillis(4_999));

        assertThat(answer("stock")).isEqualTo(first).isEqualTo("stock#1");
        assertThat(computations).hasValue(1);
    }

    @Test
    void whenItsTimeIsOverTheAnswerIsComputedAgain() {
        answer("stock");
        after(Duration.ofSeconds(5));

        assertThat(answer("stock")).isEqualTo("stock#2");
        after(Duration.ofSeconds(1));
        assertThat(answer("stock")).as("and the new one is remembered in turn").isEqualTo("stock#2");
    }

    @Test
    void eachQuestionHasItsOwnAnswer() {
        assertThat(answer("stock")).isEqualTo("stock#1");
        assertThat(answer("demand")).isEqualTo("demand#2");
        assertThat(answer("stock")).isEqualTo("stock#1");
        assertThat(memory.size()).isEqualTo(2);
    }

    @Test
    void withoutATimeNothingIsRemembered() {
        ttl.set(Duration.ZERO);

        assertThat(answer("stock")).isEqualTo("stock#1");
        assertThat(answer("stock")).isEqualTo("stock#2");
        assertThat(memory.size()).isZero();
    }

    @Test
    void theTimeIsReadOnEveryQuestionSoItCanChangeWhileRunning() {
        ttl.set(Duration.ZERO);
        answer("stock");
        ttl.set(Duration.ofSeconds(5));

        assertThat(answer("stock")).isEqualTo("stock#2");
        assertThat(answer("stock")).isEqualTo("stock#2");
    }

    @Test
    void aFailureIsNotRemembered() {
        IllegalStateException down = new IllegalStateException("down");

        assertThatThrownBy(() -> memory.get("stock", () -> {
            throw down;
        })).isSameAs(down);

        assertThat(answer("stock")).as("the next one computes it").isEqualTo("stock#1");
        assertThat(answer("stock")).isEqualTo("stock#1");
    }

    @Test
    void thoseWhoAskWhileItIsBeingComputedWaitForThatAnswer() throws Exception {
        CountDownLatch computing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        List<String> answers = new CopyOnWriteArrayList<>();
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            people.submit(() -> answers.add(memory.get("stock", () -> {
                computing.countDown();
                await(finish);
                return "stock#" + computations.incrementAndGet();
            })));
            assertThat(computing.await(10, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 30; i++) {
                people.submit(() -> answers.add(answer("stock")));
            }
            // Time passes while the first one computes: those who wait still get its answer.
            after(Duration.ofSeconds(60));
            finish.countDown();
        }

        assertThat(answers).hasSize(31).containsOnly("stock#1");
        assertThat(computations).hasValue(1);
    }

    @Test
    void thoseWhoWaitedForAnAnswerThatFailedGetTheFailure() throws Exception {
        CountDownLatch computing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch waiterAsked = new CountDownLatch(1);
        AtomicReference<Throwable> seen = new AtomicReference<>();
        ShortMemory<String, String> watched = new ShortMemory<>(ttl::get, () -> {
            // The waiter reads the time just before it finds the answer in progress.
            if (Thread.currentThread().getName().equals("waiter")) {
                waiterAsked.countDown();
            }
            return nanos.get();
        });
        Thread first = Thread.ofVirtual().start(() -> {
            try {
                watched.get("stock", () -> {
                    computing.countDown();
                    await(finish);
                    throw new IllegalStateException("down");
                });
            } catch (IllegalStateException expected) {
                // The one who computed sees its own failure.
            }
        });
        assertThat(computing.await(10, TimeUnit.SECONDS)).isTrue();
        AtomicReference<String> got = new AtomicReference<>("nothing yet");
        Thread waiter = Thread.ofVirtual().name("waiter").start(() -> {
            try {
                got.set(watched.get("stock", () -> "computed by the waiter"));
            } catch (RuntimeException failure) {
                seen.set(failure);
            }
        });
        assertThat(waiterAsked.await(10, TimeUnit.SECONDS)).isTrue();
        finish.countDown();
        first.join();
        waiter.join();

        // It waited and got the failure; or it arrived just after the failure and computed its own answer. It never
        // gets an answer that nobody computed.
        if (seen.get() != null) {
            assertThat(seen.get()).isInstanceOf(IllegalStateException.class).hasMessage("down");
            assertThat(got).hasValue("nothing yet");
        } else {
            assertThat(got).hasValue("computed by the waiter");
        }
        assertThat(watched.get("stock", () -> "fresh")).isIn("fresh", "computed by the waiter");
    }

    @Test
    void itHoldsABoundedNumberOfAnswers() {
        for (int i = 0; i < 3 * ShortMemory.MAX_ENTRIES; i++) {
            answer("odd question " + i);
        }

        assertThat(memory.size()).isPositive().isLessThanOrEqualTo(ShortMemory.MAX_ENTRIES + 1);
        assertThat(answer("odd question " + (3 * ShortMemory.MAX_ENTRIES - 1))).as("the newest is still there")
                .endsWith("#" + 3 * ShortMemory.MAX_ENTRIES);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never let the computation finish");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-243 scenario 3 (HU-15 scenario 2, idempotency; derived): given that the same readings are delivered again and
 * again, and by several consumers at the same time, when the excursion is detected, then exactly one event of each kind is published
 * and exactly one excursion is open.
 */
class Yaw243Sc3AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc3_duplicatesAndConcurrentConsumersPublishTheExcursionExactlyOnce() throws Exception {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.started", "coldchain.excursion.detected");
        for (long s = 0; s <= 30; s += 10) {
            store(fridge, s, 8.0);
        }
        int threads = 6;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                done.add(pool.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    // The same two readings from every consumer, and one of its own.
                    process(fridge, 40, 8.3, 45, 8.4, 50 + n, 8.5);
                    return null;
                }));
            }
            for (Future<?> f : done) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        for (int i = 0; i < 3; i++) {
            process(fridge, 40, 8.3, 45, 8.4);
        }

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox("coldchain.excursion.started", fridge)).isEqualTo(1);
        assertThat(outbox("coldchain.excursion.detected", fridge)).isEqualTo(1);
        List<JsonNode> messages = exactly(queue, fridge, 2);
        assertThat(messages).extracting(m -> m.get("eventType").asString())
                .containsExactlyInAnyOrder("coldchain.excursion.started", "coldchain.excursion.detected");
    }
}

package ec.yawar.gateway;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.EntityExchangeResult;

/**
 * Fires GET /api/v1/donors/me from many callers at the same instant, each with its own token (own rate limit), and
 * samples the permits of the route's bulkhead while the calls are in flight, so the tests assert how many calls were
 * really in flight at once instead of relying on how closely the requests arrived.
 */
abstract class BulkheadITSupport extends GatewayRedisITSupport {

    record Answer(int status, String retryAfter, String contentType, String body) {
    }

    @Autowired
    protected BulkheadRegistry bulkheads;

    /** The most calls the sampler saw in flight at once in the bulkhead of the last burst. */
    protected int peakInFlight;

    /** All {@code callers} requests are released together by a latch; returns every answer. */
    protected List<Answer> burst(int callers) throws InterruptedException, ExecutionException {
        var patient = client.mutate().responseTimeout(Duration.ofSeconds(30)).build();
        // Warm-up on the (instant) appointments route: the first JWKS fetch must not be raced by the burst, since
        // ThrottledJwkSource answers "not available yet" to callers that arrive while it is loading the keys.
        patient.get().uri("/api/v1/appointments/me").header("Authorization", "Bearer " + donorToken())
                .exchange().expectStatus().isOk();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            tokens.add(donorToken());
        }
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Answer>> futures = new ArrayList<>();
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger lowestAvailable = new AtomicInteger(Integer.MAX_VALUE);
        AtomicInteger limit = new AtomicInteger(0);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> sampler = pool.submit(() -> {
                while (running.get()) {
                    bulkheads.find("ms-donors").ifPresent((Bulkhead b) -> {
                        limit.set(b.getBulkheadConfig().getMaxConcurrentCalls());
                        lowestAvailable.accumulateAndGet(b.getMetrics().getAvailableConcurrentCalls(), Math::min);
                    });
                    Thread.sleep(5);
                }
                return null;
            });
            for (String token : tokens) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    EntityExchangeResult<String> r = patient.get().uri("/api/v1/donors/me")
                            .header("X-Forwarded-For", randomIp())
                            .header("Authorization", "Bearer " + token)
                            .exchange().expectBody(String.class).returnResult();
                    return new Answer(r.getStatus().value(), r.getResponseHeaders().getFirst("Retry-After"),
                            String.valueOf(r.getResponseHeaders().getContentType()), r.getResponseBody());
                }));
            }
            ready.await();
            go.countDown();
            List<Answer> answers = new ArrayList<>();
            for (Future<Answer> f : futures) {
                answers.add(f.get());
            }
            running.set(false);
            sampler.get();
            peakInFlight = lowestAvailable.get() == Integer.MAX_VALUE ? 0 : limit.get() - lowestAvailable.get();
            return answers;
        }
    }

    /** How many answers each status got, e.g. {200=10, 503=50}. */
    protected static Map<Integer, Long> statuses(List<Answer> answers) {
        return answers.stream().collect(Collectors.groupingBy(Answer::status, TreeMap::new, Collectors.counting()));
    }

    protected static long count(List<Answer> answers, int status) {
        return answers.stream().filter(a -> a.status() == status).count();
    }
}

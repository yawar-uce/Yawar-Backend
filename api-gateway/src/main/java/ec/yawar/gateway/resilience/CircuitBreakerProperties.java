package ec.yawar.gateway.resilience;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Circuit breaker, time limiter and bulkhead of every service route, one circuit each with these limits
 * (YAW-DOC-07 §9.4): opens at 50 % failures in a window of 20 calls, stays open 30 s, then lets 3 trial calls through;
 * a call longer than 2 s counts as failed.
 *
 * <p>The bulkhead limits the calls in flight <b>per route and per gateway replica</b>: {@code maxConcurrentCalls} is the
 * default of every route (a memory guard of the gateway), {@code maxConcurrentCallsByService} sets the limit of one
 * route, sized from the service behind it (see the README). A call that finds the bulkhead full is rejected at once
 * and is not a failure of the service. {@code bulkheadMaxWait} exists only to be refused when it is not zero: the
 * reactive bulkhead of Resilience4j blocks the Netty event loop while it waits.
 */
@ConfigurationProperties("yawar.gateway.circuit-breaker")
public record CircuitBreakerProperties(Integer slidingWindowSize, Float failureRateThreshold, Duration waitInOpenState,
                                       Integer halfOpenCalls, Duration timeLimit, Integer maxConcurrentCalls,
                                       Map<String, Integer> maxConcurrentCallsByService, Duration bulkheadMaxWait,
                                       Duration bulkheadRetryAfter) {

    public CircuitBreakerProperties {
        slidingWindowSize = slidingWindowSize == null ? 20 : slidingWindowSize;
        failureRateThreshold = failureRateThreshold == null ? 50f : failureRateThreshold;
        waitInOpenState = waitInOpenState == null ? Duration.ofSeconds(30) : waitInOpenState;
        halfOpenCalls = halfOpenCalls == null ? 3 : halfOpenCalls;
        timeLimit = timeLimit == null ? Duration.ofSeconds(2) : timeLimit;
        maxConcurrentCalls = maxConcurrentCalls == null ? 200 : maxConcurrentCalls;
        maxConcurrentCallsByService = maxConcurrentCallsByService == null ? Map.of() : Map.copyOf(maxConcurrentCallsByService);
        bulkheadMaxWait = bulkheadMaxWait == null ? Duration.ZERO : bulkheadMaxWait;
        bulkheadRetryAfter = bulkheadRetryAfter == null ? Duration.ofSeconds(1) : bulkheadRetryAfter;
        if (!bulkheadMaxWait.isZero()) {
            throw new IllegalArgumentException("bulkhead-max-wait must be 0: the reactive bulkhead blocks the Netty "
                    + "event loop while it waits, so a full bulkhead has to reject at once (got " + bulkheadMaxWait + ")");
        }
        if (maxConcurrentCalls < 1 || maxConcurrentCallsByService.values().stream().anyMatch(n -> n < 1)) {
            throw new IllegalArgumentException("max-concurrent-calls must be at least 1");
        }
    }

    /** Seconds a client should wait before retrying while the circuit is open. */
    public long retryAfterSeconds() {
        return waitInOpenState.toSeconds();
    }

    /** Calls in flight the route of {@code service} accepts before the bulkhead rejects the next one. */
    public int maxConcurrentCallsOf(String service) {
        return maxConcurrentCallsByService.getOrDefault(service, maxConcurrentCalls);
    }

    /** Seconds a client should wait when the bulkhead was full (at least 1, as the header is whole seconds). */
    public long bulkheadRetryAfterSeconds() {
        return Math.max(1, bulkheadRetryAfter.toSeconds());
    }
}

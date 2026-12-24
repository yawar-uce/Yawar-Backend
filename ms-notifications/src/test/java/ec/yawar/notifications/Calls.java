package ec.yawar.notifications;

import ec.yawar.platform.resilience.ExternalCallExecutor;
import ec.yawar.platform.tracing.MdcTraceContextProvider;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import java.time.Clock;
import java.time.Duration;

/** The executor of the external calls, for a test without Spring. */
public final class Calls {

    private Calls() {
    }

    public static ExternalCallExecutor within(Duration timeout) {
        return new ExternalCallExecutor(CircuitBreakerRegistry.ofDefaults(), RetryRegistry.ofDefaults(),
                BulkheadRegistry.ofDefaults(), timeout, Clock.systemUTC(), new MdcTraceContextProvider());
    }
}

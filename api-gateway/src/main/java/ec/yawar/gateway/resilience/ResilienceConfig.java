package ec.yawar.gateway.resilience;

import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4jBulkheadProvider;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4jBulkheadConfigurationBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Circuit breaker and bulkhead of every gateway route. Both are configured as the <b>default</b> of the factory, as a
 * function of the route id, so a route that is added later (ms-cold-chain, ...) gets the configured limits at once and
 * never falls back to the library defaults (a hidden bulkhead of 25 calls). The limit of one service is overridden with
 * {@code max-concurrent-calls-by-service}; a name there that is not a route id stops the startup
 * ({@link BulkheadSettingsValidator}).
 */
@Configuration(proxyBeanMethods = false)
class ResilienceConfig {

    static final String BULKHEAD_REJECTED = "yawar.gateway.bulkhead.rejected";

    /**
     * One circuit per route id (same limits), so a failing service does not open the circuit of the others. A call the
     * bulkhead rejected says nothing about the service, so it is ignored: neither a failure nor a success.
     */
    @Bean
    Customizer<ReactiveResilience4JCircuitBreakerFactory> routeCircuitBreakers(CircuitBreakerProperties p) {
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(p.slidingWindowSize())
                        .minimumNumberOfCalls(p.slidingWindowSize())
                        .failureRateThreshold(p.failureRateThreshold())
                        .waitDurationInOpenState(p.waitInOpenState())
                        .permittedNumberOfCallsInHalfOpenState(p.halfOpenCalls())
                        .ignoreExceptions(BulkheadFullException.class)
                        .build())
                .timeLimiterConfig(TimeLimiterConfig.custom().timeoutDuration(p.timeLimit()).build())
                .build());
    }

    /**
     * Spring Cloud CircuitBreaker wraps every route in a semaphore bulkhead of 25 concurrent calls unless it is
     * configured (the property {@code enableSemaphoreDefaultBulkhead=false} does not remove it). This sets the limit of
     * each route explicitly; a full bulkhead rejects at once instead of queueing the caller (the reactive bulkhead
     * would block the Netty event loop while it waits, which {@link CircuitBreakerProperties} refuses).
     */
    @Bean
    Customizer<ReactiveResilience4jBulkheadProvider> routeBulkheads(CircuitBreakerProperties p) {
        return provider -> provider.configureDefault(id -> new Resilience4jBulkheadConfigurationBuilder()
                .bulkheadConfig(BulkheadConfig.custom()
                        .maxConcurrentCalls(p.maxConcurrentCallsOf(id))
                        .maxWaitDuration(p.bulkheadMaxWait())
                        .build())
                .build());
    }

    /** Counts every call a bulkhead rejected, per route: {@code yawar.gateway.bulkhead.rejected{service}}. */
    @Bean
    BulkheadRejectionMetrics bulkheadRejectionMetrics(BulkheadRegistry bulkheads, MeterRegistry meters) {
        return new BulkheadRejectionMetrics(bulkheads, meters);
    }

    /** Fails the startup when {@code max-concurrent-calls-by-service} names something that is not a route. */
    @Bean
    BulkheadSettingsValidator bulkheadSettingsValidator(CircuitBreakerProperties p,
            GatewayProperties gateway) {
        return new BulkheadSettingsValidator(p, gateway.getRoutes().stream()
                .map(RouteDefinition::getId).toList());
    }

    /** The counter behind {@link #BULKHEAD_REJECTED}; one {@code service} tag per bulkhead (the route id). */
    static final class BulkheadRejectionMetrics {

        BulkheadRejectionMetrics(BulkheadRegistry bulkheads, MeterRegistry meters) {
            bulkheads.getEventPublisher().onEntryAdded(added -> {
                var bulkhead = added.getAddedEntry();
                Counter rejected = Counter.builder(BULKHEAD_REJECTED)
                        .description("Calls rejected because the bulkhead of the route was full")
                        .tag("service", bulkhead.getName()).register(meters);
                bulkhead.getEventPublisher().onCallRejected(event -> rejected.increment());
            });
        }
    }
}

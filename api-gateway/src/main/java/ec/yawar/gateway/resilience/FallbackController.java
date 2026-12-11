package ec.yawar.gateway.resilience;

import ec.yawar.gateway.problem.Problems;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.Map;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Fallback of the circuit breaker filters ({@code fallbackUri: forward:/fallback/<service>}): a 503 problem+json, with
 * {@code Retry-After} while the circuit is open (30 s) or the route's bulkhead is full (1 s). The forward does not pass through the security chain, which denies the path to clients.
 */
@RestController
class FallbackController {

    private final CircuitBreakerProperties properties;

    FallbackController(CircuitBreakerProperties properties) {
        this.properties = properties;
    }

    @RequestMapping("/fallback/ms-donors")
    Mono<Void> msDonors(ServerWebExchange exchange) {
        return unavailable(exchange, "The donors service is temporarily unavailable. Try again shortly.");
    }

    @RequestMapping("/fallback/ms-appointments")
    Mono<Void> msAppointments(ServerWebExchange exchange) {
        return unavailable(exchange, "The appointments service is temporarily unavailable. Try again shortly.");
    }

    /** No stale data: an old temperature shown as the current one could hide an excursion (ADR-049). */
    @RequestMapping("/fallback/ms-cold-chain")
    Mono<Void> msColdChain(ServerWebExchange exchange) {
        return unavailable(exchange, "The cold chain service is temporarily unavailable. Try again shortly.");
    }

    private Mono<Void> unavailable(ServerWebExchange exchange, String detail) {
        Object cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
        // The route is full (bulkhead): the service is fine, the gateway sheds load. A short Retry-After, because
        // the next attempt may well find room (the circuit stays closed).
        if (cause instanceof BulkheadFullException) {
            return Problems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                    "Too many requests are being processed at the moment. Try again shortly.",
                    Map.of(HttpHeaders.RETRY_AFTER, Long.toString(properties.bulkheadRetryAfterSeconds())));
        }
        // Retry-After only when the circuit is open (the next attempt will not be tried before then); a single
        // failed call gives no such promise.
        boolean open = cause instanceof CallNotPermittedException;
        Map<String, String> headers = open
                ? Map.of(HttpHeaders.RETRY_AFTER, Long.toString(properties.retryAfterSeconds())) : Map.of();
        return Problems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, detail, headers);
    }
}

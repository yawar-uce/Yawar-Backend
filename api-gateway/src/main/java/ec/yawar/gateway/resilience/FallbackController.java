package ec.yawar.gateway.resilience;

import ec.yawar.gateway.problem.Problems;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Fallback of the circuit breaker filters ({@code fallbackUri: forward:/fallback/<service>}): a 503 problem+json, with
 * {@code Retry-After} while the circuit is open (30 s) or the route's bulkhead is full (1 s). The forward does not pass through the security chain, which denies the path to clients.
 *
 * <p>A call cut by the time limit is the one case where the service may still finish the work, so it answers 504 and not
 * 503: a client must read 503 as "nothing was done, try again" and 504 as "the outcome is unknown, repeat the same
 * request with the same Idempotency-Key or look the result up".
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

    /** No stale data: a unit shown as available after it was reserved or blocked would mislead logistics. */
    @RequestMapping("/fallback/ms-inventory")
    Mono<Void> msInventory(ServerWebExchange exchange) {
        return unavailable(exchange, "The inventory service is temporarily unavailable. Try again shortly.");
    }

    /** No stale data: an old status would make a hospital or logistics act on a request that has moved on. */
    @RequestMapping("/fallback/ms-distribution")
    Mono<Void> msDistribution(ServerWebExchange exchange) {
        return unavailable(exchange, "The distribution service is temporarily unavailable. Try again shortly.");
    }

    @RequestMapping("/fallback/ms-traceability")
    Mono<Void> msTraceability(ServerWebExchange exchange) {
        return unavailable(exchange, "The traceability service is temporarily unavailable. Try again shortly.");
    }

    @RequestMapping("/fallback/ms-notifications")
    Mono<Void> msNotifications(ServerWebExchange exchange) {
        return unavailable(exchange, "The notifications service is temporarily unavailable. Try again shortly.");
    }

    /** No stale data: an old total would be read as what the campaign has achieved by now. */
    @RequestMapping("/fallback/ms-campaigns")
    Mono<Void> msCampaigns(ServerWebExchange exchange) {
        return unavailable(exchange, "The campaigns service is temporarily unavailable. Try again shortly.");
    }

    /** No stale data: an old figure of the stock or an old forecast would be read as today's. */
    @RequestMapping("/fallback/ms-analytics")
    Mono<Void> msAnalytics(ServerWebExchange exchange) {
        return unavailable(exchange, "The analytics service is temporarily unavailable. Try again shortly.");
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
        if (timedOut(cause)) {
            return Problems.write(exchange, HttpStatus.GATEWAY_TIMEOUT,
                    "The service did not answer in time, so the request may or may not have been applied. Repeat it "
                            + "with the same Idempotency-Key or check the result before trying again.", Map.of());
        }
        // Retry-After only when the circuit is open (the next attempt will not be tried before then); a single
        // failed call gives no such promise.
        boolean open = cause instanceof CallNotPermittedException;
        Map<String, String> headers = open
                ? Map.of(HttpHeaders.RETRY_AFTER, Long.toString(properties.retryAfterSeconds())) : Map.of();
        return Problems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, detail, headers);
    }

    /** The time limiter, or the HTTP client's response timeout (which the gateway reports as a 504 status exception). */
    private static boolean timedOut(Object cause) {
        for (Throwable t = cause instanceof Throwable e ? e : null; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof TimeoutException || t instanceof io.netty.handler.timeout.TimeoutException
                    || (t instanceof ResponseStatusException status
                            && status.getStatusCode().value() == HttpStatus.GATEWAY_TIMEOUT.value())) {
                return true;
            }
        }
        return false;
    }
}

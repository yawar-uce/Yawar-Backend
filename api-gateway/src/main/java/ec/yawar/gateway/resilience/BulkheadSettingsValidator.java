package ec.yawar.gateway.resilience;

import java.util.Collection;
import java.util.List;

/**
 * A limit for a service that has no route is a typo (or a route that was renamed), and it would silently leave the
 * real route on the global default. Creating this object with such a name fails, which stops the startup.
 */
final class BulkheadSettingsValidator {

    BulkheadSettingsValidator(CircuitBreakerProperties properties, Collection<String> routeIds) {
        List<String> unknown = properties.maxConcurrentCallsByService().keySet().stream()
                .filter(name -> !routeIds.contains(name)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("yawar.gateway.circuit-breaker.max-concurrent-calls-by-service names "
                    + unknown + ", which is not a route id of this gateway (routes: " + routeIds.stream().sorted().toList()
                    + ")");
        }
    }
}

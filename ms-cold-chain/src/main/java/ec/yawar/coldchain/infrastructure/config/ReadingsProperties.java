package ec.yawar.coldchain.infrastructure.config;

import ec.yawar.coldchain.domain.UnknownFridgePolicy;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Plausibility limits of the readings and the policy for unregistered sensors ({@code yawar.coldchain.readings.*}).
 *
 * @param minTemperature lowest plausible temperature (degrees Celsius)
 * @param maxTemperature highest plausible temperature
 * @param maxFuture      tolerated clock skew of a sensor ahead of this service
 * @param maxAge         oldest accepted timestamp: the replay window, as long as the Kafka retention
 * @param unknownFridge  {@code STORE} keeps readings of unregistered sensors, {@code DROP} discards them
 */
@ConfigurationProperties("yawar.coldchain.readings")
public record ReadingsProperties(
        double minTemperature,
        double maxTemperature,
        Duration maxFuture,
        Duration maxAge,
        UnknownFridgePolicy unknownFridge) {
}

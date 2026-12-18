package ec.yawar.appointments.infrastructure.persistence;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * The one fixed service clock (2090-06-10, four days before day 0 of the booking tests) shared by the booking ITs that
 * need generated slots, eligibility dates and local dates that do not depend on the wall clock. It is a top-level
 * class, imported with {@code @Import} by every such test, so they all have the same context configuration and reuse
 * one cached Spring context. The SQL still compares with the database {@code now()}.
 */
@TestConfiguration(proxyBeanMethods = false)
class FixedClockTestConfig {

    @Bean
    @Primary
    Clock fixedClock() {
        return Clock.fixed(Instant.parse("2090-06-10T15:00:00Z"), ZoneOffset.UTC);
    }
}

package ec.yawar.gateway.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CircuitBreakerPropertiesTest {

    private static CircuitBreakerProperties with(Integer maxConcurrentCalls, Map<String, Integer> byService,
                                                 Duration maxWait, Duration retryAfter) {
        return new CircuitBreakerProperties(null, null, null, null, null, maxConcurrentCalls, byService, maxWait,
                retryAfter);
    }

    @Test
    void defaults_giveABulkheadFarAboveTheLibraryDefaultOf25() {
        CircuitBreakerProperties p = with(null, null, null, null);

        assertThat(p.maxConcurrentCallsOf("ms-donors")).isEqualTo(200);
        assertThat(p.bulkheadMaxWait()).isZero();
        assertThat(p.bulkheadRetryAfterSeconds()).isEqualTo(1);
        assertThat(p.retryAfterSeconds()).isEqualTo(30);
    }

    @Test
    void perServiceLimit_overridesTheGlobalOne() {
        CircuitBreakerProperties p = with(300, Map.of("ms-donors", 50), null, null);

        assertThat(p.maxConcurrentCallsOf("ms-donors")).isEqualTo(50);
        assertThat(p.maxConcurrentCallsOf("ms-appointments")).isEqualTo(300);
    }

    @Test
    void retryAfter_isAtLeastOneWholeSecond() {
        assertThat(with(null, null, null, Duration.ofMillis(200)).bulkheadRetryAfterSeconds()).isEqualTo(1);
        assertThat(with(null, null, null, Duration.ofSeconds(5)).bulkheadRetryAfterSeconds()).isEqualTo(5);
    }

    @Test
    void aLimitBelowOne_isRejectedAtStartup() {
        assertThatThrownBy(() -> with(0, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(null, Map.of("ms-donors", 0), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBulkheadThatWaits_isRejectedAtStartup_becauseItWouldBlockTheNettyEventLoop() {
        assertThat(with(null, null, Duration.ZERO, null).bulkheadMaxWait()).isZero();
        assertThatThrownBy(() -> with(null, null, Duration.ofMillis(50), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("bulkhead-max-wait must be 0");
    }

    @Test
    void settingsValidator_acceptsLimitsOfExistingRoutes() {
        CircuitBreakerProperties p = with(null, Map.of("ms-donors", 50, "ms-appointments", 40), null, null);

        new BulkheadSettingsValidator(p, List.of("ms-donors", "ms-appointments", "ms-cold-chain"));
        new BulkheadSettingsValidator(with(null, null, null, null), List.of());
    }

    @Test
    void settingsValidator_refusesALimitForARouteThatDoesNotExist() {
        CircuitBreakerProperties p = with(null, Map.of("ms-donors", 50, "ms-appointmnts", 40), null, null);

        assertThatThrownBy(() -> new BulkheadSettingsValidator(p, List.of("ms-donors", "ms-appointments")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[ms-appointmnts]")
                .hasMessageContaining("ms-appointments");
    }
}

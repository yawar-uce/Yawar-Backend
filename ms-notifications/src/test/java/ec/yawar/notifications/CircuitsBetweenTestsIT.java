package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.platform.resilience.ExternalCallExecutor;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The circuits of Telegram and of the mail live as long as the Spring context, which the ITs of this module share, and
 * they count the calls of every test. What one test did to them must not reach the next one: otherwise a test that
 * needs Telegram finds the circuit open after the outages of other tests, and passes or fails with the order of the
 * classes.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CircuitsBetweenTestsIT extends AbstractNotificationsIT {

    private static final List<String> DEPENDENCIES = List.of("telegram", "smtp");
    /** The window of the circuit: after that many calls it decides. */
    private static final int WINDOW = 20;

    @Autowired ExternalCallExecutor calls;

    @Test
    @Order(1)
    void anOutageInOneTestOpensTheCircuit() {
        for (String dependency : DEPENDENCIES) {
            for (int i = 0; i < WINDOW; i++) {
                calls.<String>call(dependency, () -> {
                    throw new IllegalStateException("down");
                }, e -> "fallback");
            }
            assertThat(calls.circuitBreaker(dependency).getState()).as(dependency)
                    .isEqualTo(CircuitBreaker.State.OPEN);
        }
    }

    @Test
    @Order(2)
    void theNextTestFindsTheCircuitClosedAndWithNoCallCounted() {
        for (String dependency : DEPENDENCIES) {
            CircuitBreaker circuit = calls.circuitBreaker(dependency);
            assertThat(circuit.getState()).as(dependency).isEqualTo(CircuitBreaker.State.CLOSED);
            assertThat(circuit.getMetrics().getNumberOfBufferedCalls()).as("calls counted for %s", dependency)
                    .isZero();
        }
    }
}

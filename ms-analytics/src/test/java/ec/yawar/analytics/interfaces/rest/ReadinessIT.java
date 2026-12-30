package ec.yawar.analytics.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.analytics.AbstractAnalyticsIT;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Whether this replica gets traffic depends on ClickHouse, which every answer needs, and not on RabbitMQ: without the
 * broker the figures are older, not wrong, and taking every replica out would leave nobody to answer. The broker of
 * the tests is really stopped (its port refuses connections) and started again.
 */
class ReadinessIT extends AbstractAnalyticsIT {

    private static final Duration RECOVERY = Duration.ofSeconds(60);

    @Autowired HealthEndpointGroups groups;

    @BeforeEach
    void theBrokerRuns() {
        ctl("start_app");
    }

    @AfterEach
    void theBrokerIsBack() {
        ctl("start_app");
        eventually(RECOVERY, () -> assertThat(consumers("analytics.events") * consumers("analytics.training"))
                .as("both queues have a consumer again").isPositive());
    }

    @Test
    void readinessAsksClickHouseAndNotTheBroker() {
        assertThat(List.of("readinessState", "clickHouse", "rabbit")).filteredOn(groups.get("ready")::isMember)
                .containsExactly("readinessState", "clickHouse");
        assertThat(List.of("clickHouse", "rabbit")).filteredOn(groups.get("live")::isMember).isEmpty();
    }

    @Test
    void withoutTheBrokerTheReplicaStaysReadyAndGoesOnAnswering() throws Exception {
        ctl("stop_app");
        assertThat(brokerAnswers()).as("the broker is really away").isFalse();

        assertThat(ask(get("/health/ready")).getStatus()).as("ready").isEqualTo(200);
        assertThat(ask(get("/health/live")).getStatus()).as("live").isEqualTo(200);
        for (String path : List.of("/dashboard", "/expiry-risk", "/forecasts", "/models",
                "/reports?format=csv&from=2090-02-01&to=2090-03-01")) {
            assertThat(ask(get("/api/v1/analytics" + path).with(role("administrator"))).getStatus()).as(path).isEqualTo(200);
        }
        // What needs the broker says so, and is asked for again later.
        MockHttpServletResponse training = ask(post("/api/v1/analytics/models/train").with(role("administrator"))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"dataset\":\"DEMO\"}"));
        assertThat(training.getStatus()).as("a training cannot be queued").isEqualTo(503);
        assertThat(training.getHeader("Retry-After")).isNotNull();
    }

    private MockHttpServletResponse ask(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private boolean brokerAnswers() {
        try {
            return Boolean.TRUE.equals(rabbit.execute(channel -> channel.isOpen()));
        } catch (RuntimeException refused) {
            return false;
        }
    }

    private int consumers(String queue) {
        try {
            Integer consumers = rabbit.execute(channel -> channel.queueDeclarePassive(queue).getConsumerCount());
            return consumers == null ? 0 : consumers;
        } catch (RuntimeException notYet) {
            return 0;
        }
    }

    private static void ctl(String command) {
        try {
            var result = RABBIT.execInContainer("rabbitmqctl", command);
            assertThat(result.getExitCode()).as("rabbitmqctl %s: %s", command, result.getStderr()).isZero();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

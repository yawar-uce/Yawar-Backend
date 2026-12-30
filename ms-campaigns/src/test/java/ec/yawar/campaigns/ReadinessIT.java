package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
 * Whether this replica gets traffic depends on MongoDB, which every answer needs, and not on RabbitMQ: what a request
 * has to say waits in the outbox until the broker is back. The broker of the tests is really stopped (its port
 * refuses connections) and started again.
 */
class ReadinessIT extends AbstractCampaignsIT {

    private static final String DONORS = "it.readiness.donors";

    @Autowired HealthEndpointGroups groups;

    @BeforeEach
    void theBrokerRuns() {
        ctl("start_app");
    }

    @AfterEach
    void theBrokerIsBack() {
        ctl("start_app");
        rabbit.execute(channel -> channel.queueDelete(DONORS));
        for (String queue : List.of("campaigns.alerts", "campaigns.commands", "campaigns.appointments", "campaigns.donors")) {
            await().atMost(PATIENCE).until(() -> consumers(queue) > 0);
        }
    }

    @Test
    void readinessAsksMongoDbAndNotTheBroker() {
        assertThat(List.of("readinessState", "mongo", "rabbit")).filteredOn(groups.get("ready")::isMember)
                .containsExactly("readinessState", "mongo");
        assertThat(List.of("mongo", "rabbit")).filteredOn(groups.get("live")::isMember).isEmpty();
    }

    @Test
    void withoutTheBrokerTheReplicaStaysReadyAndWhatItHasToSayWaits() throws Exception {
        // The queue of ms-donors, which is not here: a command that reaches no queue is never counted as sent.
        rabbit.execute(channel -> {
            channel.queueDeclare(DONORS, true, false, false, null);
            return channel.queueBind(DONORS, "yawar.commands", "donors.resolve-audience");
        });
        ctl("stop_app");
        assertThat(brokerAnswers()).as("the broker is really away").isFalse();

        assertThat(ask(get("/health/ready")).getStatus()).as("ready").isEqualTo(200);
        assertThat(ask(get("/health/live")).getStatus()).as("live").isEqualTo(200);
        assertThat(ask(get("/api/v1/campaigns").with(role("recruitment"))).getStatus()).as("the list").isEqualTo(200);
        MockHttpServletResponse created = ask(post("/api/v1/campaigns").with(role("recruitment"))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bloodType\":\"O_NEG\",\"templateId\":\"URGENT_NEED\"}"));
        assertThat(created.getStatus()).as("a new campaign: %s", created.getContentAsString()).isEqualTo(201);
        assertThat(outboxDocuments("donors.resolve-audience")).as("its question waits").singleElement()
                .satisfies(message -> assertThat(message.get("publishedAt")).isNull());

        ctl("start_app");

        await().atMost(PATIENCE).until(() -> {
            moveClockTo(clock.instant().plusSeconds(3600));   // the time of its next attempt comes
            return outboxDocuments("donors.resolve-audience").stream()
                    .map(message -> message.get("publishedAt")).allMatch(java.util.Objects::nonNull);
        });
        assertThat(rabbit.receive(DONORS, 5_000)).as("the question reached ms-donors").isNotNull();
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

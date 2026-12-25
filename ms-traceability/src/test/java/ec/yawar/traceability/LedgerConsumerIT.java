package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.platform.envelope.Envelope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** From RabbitMQ to the ledger, as {@code docs/asyncapi/ms-traceability.yaml} says. */
class LedgerConsumerIT extends AbstractTraceabilityIT {

    private static final Path ASYNCAPI = Path.of("..", "docs", "asyncapi", "ms-traceability.yaml");

    @Autowired AmqpAdmin admin;
    @Autowired List<Declarables> topology;
    @Autowired RabbitListenerEndpointRegistry listeners;

    @BeforeEach
    void start() {
        emptyTheLedger();
        admin.purgeQueue(DLQ);
    }

    @Test
    void theQueueIsBoundToThePrefixesOfTheContract() throws Exception {
        JsonNode contract = YAMLMapper.builder().build().readTree(Files.readString(ASYNCAPI));
        Set<String> documented = new TreeSet<>();
        contract.path("channels").forEach(channel -> documented.add(channel.path("address").asString()));

        Set<String> bound = new TreeSet<>();
        topology.forEach(d -> d.getDeclarablesByType(Binding.class).stream()
                .filter(b -> b.getDestination().equals(QUEUE)).forEach(b -> bound.add(b.getRoutingKey())));

        assertThat(bound).isEqualTo(documented).hasSize(8).contains("campaigns.#", "analytics.#");
        assertThat(admin.getQueueInfo(QUEUE + ".retry")).isNotNull();
        assertThat(admin.getQueueInfo(DLQ)).isNotNull();
    }

    @Test
    void whatAnalyticsForecastsIsKeptWithItsMarkOfFictitiousData() {
        Envelope sent = publish("analytics.shortage.predicted", UUID.randomUUID().toString(), 3,
                "{\"demo\":true,\"bloodType\":\"O_NEG\",\"component\":\"RED_CELLS\",\"weeksAhead\":2}");

        try {
            await().atMost(PATIENCE).until(() -> !rows().isEmpty());
        } catch (ConditionTimeoutException nothingArrived) {
            // The assertion below says it.
        }

        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.event().eventType()).isEqualTo("analytics.shortage.predicted");
            assertThat(row.event().aggregateId()).isEqualTo(sent.aggregateId());
            assertThat(row.event().payload())
                    .isEqualTo("{\"bloodType\":\"O_NEG\",\"component\":\"RED_CELLS\",\"demo\":true,\"weeksAhead\":2}");
            assertThat(row.isIntact()).isTrue();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"donors.donor.registered", "appointments.donation.recorded", "inventory.unit.registered",
            "coldchain.excursion.closed", "distribution.request.created", "notifications.notification.sent", "campaigns.campaign.closed",
            "inventory.something.nobody.knows"})
    void everyEventOfTheExchangeIsKeptAlsoOfAnUnknownType(String type) {
        Envelope sent = publish(type, UUID.randomUUID().toString(), 7, "{\"b\":1,\"a\":[true]}");

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.event().eventType()).isEqualTo(type);
            assertThat(row.event().aggregateId()).isEqualTo(sent.aggregateId());
            assertThat(row.event().aggregateVersion()).isEqualTo(7);
            assertThat(row.event().producer()).isEqualTo(sent.producer());
            assertThat(row.event().correlationId()).isEqualTo(sent.correlationId());
            assertThat(row.event().payload()).isEqualTo("{\"a\":[true],\"b\":1}");
            assertThat(row.isIntact()).isTrue();
        }));
    }

    @Test
    void threeDeliveriesLeaveOneRow() {
        Envelope event = envelope("inventory.unit.registered", UUID.randomUUID().toString(), 1, "{}");
        send(event);
        send(event);
        send(event);
        Envelope last = publish("inventory.unit.available", UUID.randomUUID().toString(), 2, "{}");

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows())
                .extracting(row -> row.event().eventId()).contains(last.eventId()));
        await().atMost(PATIENCE).until(() -> admin.getQueueInfo(QUEUE).getMessageCount() == 0);
        assertThat(rows()).extracting(row -> row.event().eventId())
                .containsExactlyInAnyOrder(event.eventId(), last.eventId());
    }

    @Test
    void noRowHoldsTheKeycloakAccountOfAPerson() {
        String userId = UUID.randomUUID().toString();
        publish("donors.eligibility.changed", UUID.randomUUID().toString(), 1,
                "{\"donorId\":\"d-1\",\"userId\":\"" + userId + "\",\"nested\":[{\"userId\":\"" + userId + "\"}]}");

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows()).hasSize(1));
        assertThat(jdbc.sql("SELECT row_to_json(l)::text FROM event_ledger l").query(String.class).single())
                .doesNotContain(userId).doesNotContainIgnoringCase("userId").contains("d-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"this is not json", "{\"eventType\":\"inventory.unit.registered\"}"})
    void whatIsNotAnEnvelopeGoesToTheDeadLetterQueueAndTheNextOneIsKept(String body) {
        rabbit.send(EVENTS, "inventory.unit.registered", MessageBuilder.withBody(body.getBytes()).build());
        publish("inventory.unit.registered", UUID.randomUUID().toString(), 1, "{}");

        Message dead = rabbit.receive(DLQ, PATIENCE.toMillis());
        assertThat(dead).isNotNull();
        assertThat(new String(dead.getBody())).isEqualTo(body);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows()).hasSize(1));
    }

    @Test
    void whatArrivesWhileTheServiceIsDownIsProcessedWhenItComesBack() {
        listeners.getListenerContainers().forEach(container -> container.stop());
        try {
            for (int i = 0; i < 25; i++) {
                publish("inventory.unit.registered", UUID.randomUUID().toString(), 1, "{}");
            }
            await().during(Duration.ofMillis(300)).atMost(PATIENCE).untilAsserted(() -> assertThat(rows()).isEmpty());
        } finally {
            listeners.getListenerContainers().forEach(container -> container.start());
        }

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows()).hasSize(25));
        assertTheChainIsWhole();
    }
}

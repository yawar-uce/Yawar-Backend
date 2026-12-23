package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.Slot;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox relay of yawar-platform really delivers the appointment events to {@code yawar.events} (RabbitMQ 4.2 in
 * a container) with the routing key of the event, the Yawar envelope, and one message per fact (delivery is at
 * least once, so a redelivered eventId is counted once). Delivery is awaited with Awaitility on the broker confirms
 * (rows marked published), never with sleeps.
 *
 * <p>Lives in this package to share the Spring context of the other booking ITs (no new context).
 */
class AppointmentEventsRelayIT extends AbstractBookingIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;

    private Queue queue;

    @BeforeEach
    void bindAQueueToTheAppointmentEvents() {
        // The relay drops events nobody is bound to, so the queue must exist before the first operation.
        TopicExchange exchange = new TopicExchange("yawar.events", true, false);
        admin.declareExchange(exchange);
        queue = new Queue("relay-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with("appointments.appointment.*"));
    }

    @AfterEach
    void deleteTheQueue() {
        admin.deleteQueue(queue.getName());
    }

    @Test
    void eachFactIsDeliveredWithItsRoutingKeyAndEnvelope() {
        Slot from = slot(0, 2);
        Slot to = slot(24, 2);
        String user = donor();

        Appointment appointment = booking.book(user, from.id(), key());
        booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion());
        booking.cancel(user, appointment.getId());

        awaitPublished("payload->>'appointmentId' = '" + appointment.getId() + "'", 4);
        List<Delivery> delivered = drain(appointment.getId().toString());

        // Delivery order is NOT asserted, because the platform does not promise one: the relay sends a whole batch
        // before it awaits the confirms, failed rows are retried later, and other relays (replicas, or the cached
        // contexts of this JVM) take other rows with FOR UPDATE SKIP LOCKED. Messages are identified by content.
        assertThat(delivered).extracting(Delivery::routingKey).containsExactlyInAnyOrder(
                "appointments.appointment.booked", "appointments.appointment.cancelled",
                "appointments.appointment.booked", "appointments.appointment.cancelled");
        assertThat(delivered).extracting(d -> d.body().at("/payload/reason").asString())
                .containsExactlyInAnyOrder("", "RESCHEDULED", "", "DONOR");
        assertThat(delivered).extracting(d -> d.body().get("eventType").asString())
                .isEqualTo(delivered.stream().map(Delivery::routingKey).toList());
        assertThat(delivered).allSatisfy(d -> {
            assertThat(d.exchange()).isEqualTo("yawar.events");
            assertThat(d.body().get("producer").asString()).isEqualTo("ms-appointments");
            assertThat(d.body().get("schemaVersion").asInt()).isEqualTo(1);
            assertThat(d.body().get("correlationId").asString()).isNotBlank();
            assertThat(d.body().get("aggregateId").asString()).isEqualTo(appointment.getId().toString());
            assertThat(d.messageId()).isEqualTo(d.body().get("eventId").asString());
        });
        assertThat(new HashSet<>(delivered.stream().map(d -> d.body().get("eventId").asString()).toList()))
                .as("every message has its own eventId").hasSize(4);
        // the reschedule pair: the freed place and the new one, of the same appointment
        assertThat(delivered).filteredOn(d -> "RESCHEDULED".equals(d.body().at("/payload/reason").asString()))
                .singleElement().satisfies(d -> assertThat(d.body().at("/payload/slotId").asString())
                        .isEqualTo(from.id().toString()));
        assertThat(delivered).filteredOn(d -> to.id().toString().equals(d.body().at("/payload/slotId").asString()))
                .extracting(Delivery::routingKey).contains("appointments.appointment.booked");
    }

    @Test
    void parallelBookingsAndRepeatsReachTheBrokerOncePerFact() throws Exception {
        Slot slot = slot(0, 5);
        List<String> users = new ArrayList<>();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String user = donor();
            users.add(user);
            String key = key();
            // every donor asks twice with the same key, so the repeats race with the first requests
            tasks.add(() -> tryBook(user, slot, key));
            tasks.add(() -> tryBook(user, slot, key));
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            for (Future<Object> f : pool.invokeAll(tasks)) {
                f.get();
            }
        }

        assertThat(booked(slot)).isEqualTo(5);
        awaitPublished("payload->>'slotId' = '" + slot.id() + "'", 5);
        List<Delivery> delivered = drain(null);

        List<JsonNode> ofSlot = delivered.stream().map(Delivery::body)
                .filter(b -> slot.id().toString().equals(b.at("/payload/slotId").asString())).toList();
        assertThat(ofSlot).hasSize(5);
        assertThat(ofSlot).extracting(b -> b.at("/payload/appointmentId").asString()).doesNotHaveDuplicates();
        assertThat(ofSlot).extracting(b -> b.get("eventType").asString())
                .containsOnly("appointments.appointment.booked");
    }

    /** Books and swallows the business refusals (a full slot): the test looks at what was announced. */
    private Object tryBook(String user, Slot slot, String key) {
        try {
            return booking.book(user, slot.id(), key);
        } catch (RuntimeException refused) {
            return refused;
        }
    }

    /** Waits until the relay has published (broker-confirmed) the expected number of rows matching the filter. */
    private void awaitPublished(String payloadFilter, int expected) {
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            long published = jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NOT NULL AND "
                    + "event_type LIKE 'appointments.appointment.%' AND " + payloadFilter)
                    .query(Long.class).single();
            assertThat(published).isEqualTo(expected);
        });
    }

    /**
     * Everything in the queue now, in arrival order and once per eventId, optionally only the events of one
     * appointment (the queue may hold events of other tests that were still pending). Rows are marked published after
     * the broker routed and confirmed them, so once {@link #awaitPublished} returned, a short receive timeout only has
     * to see "empty".
     */
    private List<Delivery> drain(String appointmentId) {
        List<Delivery> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Message message;
        while ((message = rabbit.receive(queue.getName(), 3_000)) != null) {
            JsonNode body = JSON.readTree(message.getBody());
            if (!seen.add(body.get("eventId").asString())) {
                continue; // at-least-once: a redelivery of the same eventId is the same fact, not a second one
            }
            if (appointmentId == null || appointmentId.equals(body.at("/payload/appointmentId").asString())) {
                all.add(new Delivery(message.getMessageProperties().getReceivedRoutingKey(),
                        message.getMessageProperties().getReceivedExchange(),
                        message.getMessageProperties().getMessageId(), body));
            }
        }
        return all;
    }

    private record Delivery(String routingKey, String exchange, String messageId, JsonNode body) {
    }
}

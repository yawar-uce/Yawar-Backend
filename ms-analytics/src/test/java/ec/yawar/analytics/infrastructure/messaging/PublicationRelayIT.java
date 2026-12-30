package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.publication.EventPublisher;
import ec.yawar.analytics.application.publication.PublicationFailedException;
import ec.yawar.analytics.application.publication.PublicationRelay;
import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.publication.Publication;
import ec.yawar.platform.envelope.Envelope;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The relay on real RabbitMQ and ClickHouse: what the service has instead of a transactional outbox. A queue of the
 * test listens to {@code analytics.#} on {@code yawar.events}, as another service would.
 */
class PublicationRelayIT extends AbstractAnalyticsIT {

    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");
    private static final long SOON = 2_000;

    @Autowired PublicationRelay relay;
    @Autowired PublicationStore publications;
    @Autowired EventPublisher publisher;
    @Autowired Clock clock;

    private String listener;

    @BeforeEach
    void aServiceListens() {
        History.clear(clickHouse);
        listener = "it.analytics.listener." + UUID.randomUUID();
        rabbit.execute(channel -> {
            // Exclusive: it goes away with the connection. Not auto-delete: it would go away after the first read.
            channel.queueDeclare(listener, false, true, false, Map.of());
            channel.queueBind(listener, "yawar.events", "analytics.shortage.*");
            channel.queueBind(listener, "yawar.events", "analytics.forecast.*");
            return null;
        });
    }

    private Publication shortage(String week) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bloodType", "O_NEG");
        payload.put("component", "RBC");
        payload.put("weekStart", week);
        payload.put("forecastDemand", 14.5);
        payload.put("low", 10.0);
        payload.put("high", 19.0);
        payload.put("availableUnits", 6);
        payload.put("modelVersion", 3);
        payload.put("dataset", "DEMO");
        payload.put("demo", true);
        Publication publication = Publication.of("analytics.shortage.predicted", "DEMO:O_NEG:RBC:" + week, 1,
                Instant.parse("2090-03-04T14:00:00Z"), RUN, payload);
        assertThat(publications.add(publication)).as("kept to be published").isTrue();
        return publication;
    }

    /** Everything the listener has received and receives in the next moment. */
    private List<Message> received() {
        List<Message> messages = new ArrayList<>();
        for (Message message = rabbit.receive(listener, SOON); message != null;
                message = rabbit.receive(listener, SOON)) {
            messages.add(message);
        }
        return messages;
    }

    private static String body(Message message) {
        return new String(message.getBody(), StandardCharsets.UTF_8);
    }

    @Test
    void whatWaitsGoesOutInTheYawarEnvelopeAndIsMarked() {
        Publication written = shortage("2090-03-06");

        int published = relay.relay();

        assertThat(published).isEqualTo(1);
        List<Message> messages = received();
        assertThat(messages).hasSize(1);
        Message message = messages.getFirst();
        Envelope envelope = codec.read(message.getBody());
        assertThat(envelope.eventId()).isEqualTo(written.eventId());
        assertThat(envelope.eventType()).isEqualTo("analytics.shortage.predicted");
        assertThat(envelope.aggregateId()).isEqualTo("DEMO:O_NEG:RBC:2090-03-06");
        assertThat((long) envelope.aggregateVersion()).isEqualTo(1L);
        assertThat(envelope.occurredAt()).isEqualTo(Instant.parse("2090-03-04T14:00:00Z"));
        assertThat((long) envelope.schemaVersion()).isEqualTo(1L);
        assertThat(envelope.correlationId()).isEqualTo(RUN.toString());
        assertThat(envelope.causationId()).isNull();
        assertThat(envelope.producer()).isEqualTo("ms-analytics");
        assertThat(envelope.payload()).isEqualTo(codec.mapper().readTree("""
                {"bloodType": "O_NEG", "component": "RBC", "weekStart": "2090-03-06", "forecastDemand": 14.5,
                 "low": 10.0, "high": 19.0, "availableUnits": 6, "modelVersion": 3, "dataset": "DEMO", "demo": true}
                """));
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("analytics.shortage.predicted");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(written.eventId().toString());
        assertThat(message.getMessageProperties().getType()).isEqualTo("analytics.shortage.predicted");
        assertThat(message.getMessageProperties().getAppId()).isEqualTo("ms-analytics");
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getReceivedDeliveryMode().name()).isEqualTo("PERSISTENT");
        assertThat((Object) message.getMessageProperties().getHeader("x-correlation-id")).isEqualTo(RUN.toString());
        assertThat(publications.pending(10)).isEmpty();
        assertThat(relay.relay()).as("a second round has nothing to do").isZero();
        assertThat(received()).isEmpty();
    }

    @Test
    void ifTheServiceStopsBeforePublishingTheMessageGoesOutOnceWhenItComesBack() {
        Publication written = shortage("2090-03-06");
        // The replica that wrote it never got to send it: its broker connection was gone.
        EventPublisher noBroker = publication -> {
            throw new PublicationFailedException("no publisher confirm within timeout");
        };
        assertThat(new PublicationRelay(publications, noBroker, clock).relay()).isZero();
        assertThat(received()).isEmpty();
        assertThat(publications.pending(10)).containsExactly(written);

        int published = relay.relay();

        assertThat(published).isEqualTo(1);
        assertThat(received()).extracting(message -> codec.read(message.getBody()).eventId())
                .containsExactly(written.eventId());
    }

    @Test
    void ifTheServiceStopsAfterPublishingTheRepeatedMessageIsTheSameWithTheSameId() {
        Publication written = shortage("2090-03-06");
        // The replica that sent it stopped before it could mark it.
        AtomicBoolean stopped = new AtomicBoolean();
        PublicationStore stopsBeforeMarking = new PublicationStore() {
            @Override
            public boolean add(Publication publication) {
                return publications.add(publication);
            }

            @Override
            public List<Publication> pending(int limit) {
                return publications.pending(limit);
            }

            @Override
            public void published(Publication publication, Instant at) {
                stopped.set(true);
                throw new AnalyticsUnavailableException("stopped", null);
            }
        };
        assertThatThrownBy(() -> new PublicationRelay(stopsBeforeMarking, publisher, clock).relay())
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(stopped).isTrue();
        assertThat(publications.pending(10)).containsExactly(written);

        int published = relay.relay();

        assertThat(published).isEqualTo(1);
        List<Message> messages = received();
        assertThat(messages).hasSize(2);
        assertThat(messages).extracting(message -> codec.read(message.getBody()).eventId())
                .containsOnly(written.eventId());
        assertThat(body(messages.get(1))).as("byte for byte the same message").isEqualTo(body(messages.get(0)));
        assertThat(publications.pending(10)).isEmpty();
    }

    @Test
    void twoReplicasAtTheSameTimePublishEverythingAndARepeatedMessageKeepsItsId() throws Exception {
        Set<String> written = new TreeSet<>();
        for (int week = 1; week <= 20; week++) {
            written.add(shortage("week-" + week).eventId().toString());
        }
        PublicationRelay otherReplica = new PublicationRelay(publications, publisher, clock);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService replicas = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> rounds = new ArrayList<>();
            for (PublicationRelay replica : List.of(relay, otherReplica)) {
                rounds.add(replicas.submit(() -> {
                    start.await();
                    return replica.relay();
                }));
            }
            start.countDown();
            int marked = 0;
            for (Future<Integer> round : rounds) {
                marked += round.get(60, TimeUnit.SECONDS);
            }
            assertThat(marked).as("each replica published what it saw waiting").isBetween(20, 40);
        } finally {
            replicas.shutdownNow();
        }

        List<Message> messages = received();
        Map<String, String> bodies = new LinkedHashMap<>();
        for (Message message : messages) {
            String id = codec.read(message.getBody()).eventId().toString();
            assertThat(bodies.getOrDefault(id, body(message))).as("every copy of " + id + " is the same message")
                    .isEqualTo(body(message));
            bodies.put(id, body(message));
        }
        assertThat(bodies.keySet()).as("everything was published, and nothing that was not written")
                .containsExactlyInAnyOrderElementsOf(written);
        assertThat(messages.size()).as("at most one copy per replica").isBetween(20, 40);
        assertThat(publications.pending(100)).isEmpty();
    }

    @Test
    void anEventNobodyListensToYetCountsAsPublished() {
        Publication unheard = Publication.of("analytics.nobody.listens", "DEMO", 1, NOW, RUN, Map.of("dataset", "DEMO"));
        assertThat(publications.add(unheard)).isTrue();

        int published = relay.relay();

        assertThat(published).isEqualTo(1);
        assertThat(publications.pending(10)).isEmpty();
        assertThat(received()).isEmpty();
    }
}

package ec.yawar.analytics.infrastructure.messaging;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.requestCreated;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.application.model.TrainingRequests;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.publication.Publication;
import ec.yawar.platform.envelope.Envelope;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.yaml.snakeyaml.Yaml;

/**
 * From a training to the events another service receives, on real ClickHouse and RabbitMQ, as
 * docs/asyncapi/ms-analytics.yaml describes them. A queue of the test listens as ms-campaigns would. Now is Saturday
 * 4 March 2090: the last whole week is that of Monday 20 February and next week starts on Monday 6 March.
 */
class ShortageEventsIT extends AbstractAnalyticsIT {

    private static final String BANK = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final String SWITCH = "it-demo-shortages";

    @Autowired TrainingRequests requests;
    @Autowired RunStore runs;
    @Autowired DemoDataService demoData;
    @Autowired ConfigurableEnvironment environment;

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

    @AfterEach
    void everythingEnds() {
        environment.getPropertySources().remove(SWITCH);
        theTrainingsEnd();
    }

    private void publishDemoShortages() {
        Map<String, Object> on = new HashMap<>();
        on.put("yawar.analytics.demo.publish-shortages", "true");
        environment.getPropertySources().addFirst(new MapPropertySource(SWITCH, on));
    }

    /** Asks for a training as the API does and waits for its end. */
    private TrainingRun train(String key, Dataset dataset) {
        TrainingRun asked = requests.request(key, dataset);
        assertThat(asked).as("the run of " + key).isNotNull();
        eventually(PATIENCE, () -> assertThat(runs.find(asked.id())).map(TrainingRun::status)
                .contains(TrainingRun.Status.SUCCEEDED));
        theTrainingsEnd();
        return runs.find(asked.id()).orElseThrow();
    }

    /** What the listener has received by now: the trainings have ended, so nothing else is on its way. */
    private List<Envelope> received() {
        List<Envelope> envelopes = new ArrayList<>();
        for (Message message = rabbit.receive(listener, 500); message != null;
                message = rabbit.receive(listener, 500)) {
            assertThat(message.getMessageProperties().getReceivedRoutingKey())
                    .isEqualTo(codec.read(message.getBody()).eventType());
            envelopes.add(codec.read(message.getBody()));
        }
        return envelopes;
    }

    @SuppressWarnings("unchecked")
    private static void assertMembers(Envelope envelope, String schema) {
        Map<String, Object> schemas;
        try (Reader reader = Files.newBufferedReader(Path.of("..", "docs", "asyncapi", "ms-analytics.yaml"))) {
            Map<String, Object> document = new Yaml().load(reader);
            schemas = (Map<String, Object>) ((Map<String, Object>) document.get("components")).get("schemas");
        } catch (IOException e) {
            throw new AssertionError("the contract cannot be read", e);
        }
        Map<String, Object> properties = (Map<String, Object>) ((Map<String, Object>) schemas.get(schema)).get("properties");
        assertThat(new TreeSet<>(envelope.payload().propertyNames())).as(schema).isNotEmpty()
                .isEqualTo(new TreeSet<>(properties.keySet()));
    }

    /**
     * Six whole weeks in which the hospitals asked for 5 units of O negative red cells and 1 of A positive plasma a
     * week. In stock: of the first, two units that last and one that expires on Sunday; of the second, three that last.
     */
    private void aNetworkThatWillRunShortOfONegative() {
        List<History.Event> events = new ArrayList<>();
        LocalDate monday = LocalDate.parse("2090-01-16");
        for (int week = 0; week < 6; week++) {
            Instant wednesday = monday.plusWeeks(week).plusDays(2).atTime(12, 0).atZone(ZoneId.of("America/Guayaquil"))
                    .toInstant();
            events.add(requestCreated("rbc-" + week, wednesday, "O_NEG", "RBC", 5));
            events.add(requestCreated("plasma-" + week, wednesday, "A_POS", "PLASMA", 1));
        }
        Instant stocked = Instant.parse("2090-03-01T12:00:00Z");
        Instant lasts = Instant.parse("2090-06-01T00:00:00Z");
        events.add(available("rbc-1", 2, stocked, BANK, "O_NEG", "RBC", lasts));
        events.add(available("rbc-2", 2, stocked, BANK, "O_NEG", "RBC", lasts));
        events.add(available("rbc-3", 2, stocked, BANK, "O_NEG", "RBC", Instant.parse("2090-03-05T20:00:00Z")));
        for (int unit = 1; unit <= 3; unit++) {
            events.add(available("plasma-" + unit, 2, stocked, BANK, "A_POS", "PLASMA", lasts));
        }
        History.write(clickHouse, NOW.minusSeconds(60), events);
    }

    @Test
    void aTrainingPublishesTheNewVersionAndTheShortageOfNextWeekOnce() {
        aNetworkThatWillRunShortOfONegative();

        TrainingRun run = train("shortage-key-0001", Dataset.REAL);

        assertThat(run.outcome()).isEqualTo(Outcome.PROMOTED);
        List<Envelope> envelopes = received();
        assertThat(envelopes).extracting(envelope -> envelope.eventType() + " " + envelope.aggregateId())
                .containsExactlyInAnyOrder("analytics.forecast.updated REAL",
                        "analytics.shortage.predicted REAL:O_NEG:RBC:2090-03-06");
        Envelope shortage = envelopes.stream().filter(one -> one.eventType().endsWith("predicted")).findFirst()
                .orElseThrow();
        assertMembers(shortage, "ShortagePredicted");
        assertThat(shortage.payload()).isEqualTo(codec.mapper().readTree("""
                {"bloodType": "O_NEG", "component": "RBC", "weekStart": "2090-03-06", "forecastDemand": 5.0,
                 "low": 5.0, "high": 5.0, "availableUnits": 2, "modelVersion": 1, "dataset": "REAL", "demo": false}
                """));
        assertThat(shortage.eventId())
                .isEqualTo(Publication.idOf("analytics.shortage.predicted", "REAL:O_NEG:RBC:2090-03-06", 1));
        assertThat((long) shortage.aggregateVersion()).isEqualTo(1L);
        assertThat(shortage.correlationId()).isEqualTo(run.id().toString());
        assertThat(shortage.producer()).isEqualTo("ms-analytics");
        assertThat(shortage.occurredAt()).isEqualTo(NOW);
        Envelope updated = envelopes.stream().filter(one -> one.eventType().endsWith("updated")).findFirst()
                .orElseThrow();
        assertMembers(updated, "ForecastUpdated");
        assertThat(updated.eventId()).isEqualTo(Publication.idOf("analytics.forecast.updated", "REAL", 1));
        assertThat((long) updated.aggregateVersion()).isEqualTo(1L);
        assertThat(updated.correlationId()).isEqualTo(run.id().toString());
        assertThat(updated.payload().path("modelVersion").asInt()).isEqualTo(1);
        assertThat(updated.payload().path("dataset").asString()).isEqualTo("REAL");
        assertThat(updated.payload().path("weekStart").asString()).isEqualTo("2090-02-27");
        assertThat(updated.payload().path("trainedAt").asString()).isEqualTo("2090-03-04T15:00:00Z");
        assertThat(updated.payload().path("series").asInt()).isEqualTo(32);

        TrainingRun again = train("shortage-key-0002", Dataset.REAL);

        assertThat(again.outcome()).as("the same weeks: the model stays").isEqualTo(Outcome.KEPT_CURRENT);
        assertThat(received()).as("the shortage of that week was already said").isEmpty();
    }

    @Test
    void theShortagesOfFictitiousDemandArePublishedOnlyWhenTurnedOnAndAlwaysSayThatTheyAre() {
        demoData.generate();

        TrainingRun run = train("demo-shortage-0001", Dataset.DEMO);

        assertThat(run.outcome()).isEqualTo(Outcome.PROMOTED);
        assertThat(received()).extracting(envelope -> envelope.eventType() + " " + envelope.aggregateId())
                .as("by default the fictitious shortages stay inside").containsExactly("analytics.forecast.updated DEMO");

        publishDemoShortages();
        train("demo-shortage-0002", Dataset.DEMO);

        List<Envelope> shortages = received();
        assertThat(shortages).as("no unit is fictitious: every expected demand is a shortage").hasSizeBetween(20, 32);
        assertThat(shortages).extracting(Envelope::eventId).doesNotHaveDuplicates();
        assertThat(shortages).allSatisfy(shortage -> {
            assertThat(shortage.eventType()).isEqualTo("analytics.shortage.predicted");
            assertMembers(shortage, "ShortagePredicted");
            assertThat(shortage.payload().path("demo").asBoolean()).isTrue();
            assertThat(shortage.payload().path("dataset").asString()).isEqualTo("DEMO");
            assertThat(shortage.payload().path("weekStart").asString()).isEqualTo("2090-03-06");
            assertThat(shortage.payload().path("availableUnits").asInt()).isZero();
            assertThat(shortage.payload().path("forecastDemand").asDouble()).isGreaterThan(0);
            assertThat(shortage.payload().path("modelVersion").asInt()).isEqualTo(1);
            assertThat(shortage.aggregateId()).isEqualTo("DEMO:" + shortage.payload().path("bloodType").asString() + ":"
                    + shortage.payload().path("component").asString() + ":2090-03-06");
            assertThat(shortage.eventId())
                    .isEqualTo(Publication.idOf("analytics.shortage.predicted", shortage.aggregateId(), 1));
        });

        train("demo-shortage-0003", Dataset.DEMO);

        assertThat(received()).as("once per blood type, component, week and dataset").isEmpty();
    }
}

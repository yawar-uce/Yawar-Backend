package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.DefaultConsumer;
import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.model.ModelStore;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.application.model.TrainingRequests;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.model.TrainingRun.Status;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import ec.yawar.platform.envelope.Envelope;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** The queue of the trainings on real RabbitMQ, with real ClickHouse behind. */
class TrainingQueueIT extends AbstractAnalyticsIT {

    @Autowired TrainingRequests requests;
    @Autowired RunStore runs;
    @Autowired ModelStore models;
    @Autowired DemoDataService demoData;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
        for (String table : List.of("model_versions", "forecasts", "training_runs")) {
            clickHouse.execute("TRUNCATE TABLE " + table, Map.of());
        }
    }

    /** A training that is still running would write after the next test empties the tables. */
    @AfterEach
    void everyTrainingEnds() {
        theTrainingsEnd();
    }

    /** What the broker says of a queue (its management API). */
    private JsonNode broker(String path) {
        try {
            String credentials = Base64.getEncoder().encodeToString(
                    (RABBIT.getAdminUsername() + ":" + RABBIT.getAdminPassword()).getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> answer = HttpClient.newHttpClient().send(HttpRequest
                    .newBuilder(URI.create(RABBIT.getHttpUrl() + "/api/" + path))
                    .header("Authorization", "Basic " + credentials).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(answer.statusCode()).as("GET /api/" + path).isEqualTo(200);
            return codec.mapper().readTree(answer.body());
        } catch (java.io.IOException e) {
            throw new AssertionError("the broker did not answer", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }

    @Test
    void theQueueOfTheTrainingsHasASingleActiveConsumerAndItsRetryAndDeadLetterQueues() {
        JsonNode queue = broker("queues/%2F/analytics.training");

        assertThat(queue.path("type").asString()).isEqualTo("quorum");
        assertThat(queue.path("durable").asBoolean()).isTrue();
        assertThat(queue.path("arguments").path("x-single-active-consumer").asBoolean()).isTrue();
        assertThat(queue.path("arguments").path("x-dead-letter-routing-key").asString())
                .isEqualTo("analytics.training.retry");
        assertThat(broker("queues/%2F/analytics.training.retry").path("type").asString()).isEqualTo("quorum");
        assertThat(broker("queues/%2F/analytics.training.dlq").path("type").asString()).isEqualTo("quorum");
        assertThat(broker("queues/%2F/analytics.training/bindings")).anySatisfy(binding -> {
            assertThat(binding.path("source").asString()).isEqualTo("yawar.commands");
            assertThat(binding.path("routing_key").asString()).isEqualTo("analytics.train");
        });
    }

    @Test
    void aRequestedTrainingIsTakenFromTheQueueAndEndsWithTheFirstVersion() {
        demoData.generate();

        TrainingRun asked = requests.request("it-key-0001", Dataset.DEMO);

        assertThat(asked).isNotNull();
        assertThat(asked.trigger()).isEqualTo(Trigger.MANUAL);
        eventually(PATIENCE, () -> assertThat(runs.find(asked.id())).map(TrainingRun::status)
                .contains(Status.SUCCEEDED));
        TrainingRun done = runs.find(asked.id()).orElseThrow();
        assertThat(done.outcome()).isEqualTo(Outcome.PROMOTED);
        assertThat(done.modelVersion()).isEqualTo(1);
        ModelVersion current = models.current(Dataset.DEMO).orElseThrow();
        assertThat(current.status()).isEqualTo(ModelStatus.CURRENT);
        assertThat(current.runId()).isEqualTo(asked.id());
        assertThat(current.model().weeksUsed()).isEqualTo(156);
        assertThat(current.model().series("O_POS", "RBC").forecast().method()).isIn(ForecastMethod.HOLT_WINTERS,
                ForecastMethod.HOLT, ForecastMethod.MOVING_AVERAGE);
        assertThat(models.forecast(Dataset.DEMO)).map(forecast -> forecast.modelVersion()).contains(1);
        assertThat(models.current(Dataset.REAL)).as("the other dataset was not touched").isEmpty();
    }

    @Test
    void theCommandIsAYawarEnvelopeWhoseIdIsTheRun() throws Exception {
        assertThat(broker("queues/%2F/analytics.training").path("name").asString()).isEqualTo("analytics.training");
        // A second queue on the same command sees what the service sends to itself.
        String copy = "it.training.copy." + UUID.randomUUID();
        rabbit.execute(channel -> {
            channel.queueDeclare(copy, false, true, true, Map.of());
            channel.queueBind(copy, "yawar.commands", "analytics.train");
            return null;
        });

        TrainingRun asked = requests.weekly(Dataset.REAL);

        assertThat(asked).isNotNull();
        Message message = rabbit.receive(copy, PATIENCE.toMillis());
        assertThat(message).as("the command").isNotNull();
        Envelope envelope = codec.read(message.getBody());
        assertThat(envelope.eventId()).isEqualTo(asked.id());
        assertThat(envelope.eventType()).isEqualTo("analytics.train");
        assertThat(envelope.aggregateId()).isEqualTo(asked.id().toString());
        assertThat(envelope.aggregateVersion()).isEqualTo(1);
        assertThat(envelope.correlationId()).isEqualTo(asked.id().toString());
        assertThat(envelope.producer()).isEqualTo("ms-analytics");
        assertThat(envelope.occurredAt()).isEqualTo(NOW);
        assertThat(envelope.payload().propertyNames()).containsExactlyInAnyOrder("runId", "dataset", "trigger");
        assertThat(envelope.payload().path("runId").asString()).isEqualTo(asked.id().toString());
        assertThat(envelope.payload().path("dataset").asString()).isEqualTo("REAL");
        assertThat(envelope.payload().path("trigger").asString()).isEqualTo("SCHEDULED");
        assertThat(message.getMessageProperties().getReceivedDeliveryMode().name()).isEqualTo("PERSISTENT");
        // Without history the run ends with no data, and it ends: the service took its own command.
        eventually(PATIENCE, () -> assertThat(runs.find(asked.id())).map(TrainingRun::outcome)
                .contains(Outcome.NO_DATA));
    }

    @Test
    void withTwoReplicasOnlyOneOfThemIsHandedTheTrainings() throws Exception {
        // A second replica: another consumer on the same queue, from another connection.
        assertThat(broker("queues/%2F/analytics.training").path("name").asString()).isEqualTo("analytics.training");
        com.rabbitmq.client.ConnectionFactory factory = new com.rabbitmq.client.ConnectionFactory();
        factory.setHost(RABBIT.getHost());
        factory.setPort(RABBIT.getAmqpPort());
        factory.setUsername(RABBIT.getAdminUsername());
        factory.setPassword(RABBIT.getAdminPassword());
        try (Connection connection = factory.newConnection("second-replica")) {
            Channel channel = connection.createChannel();
            java.util.concurrent.atomic.AtomicInteger taken = new java.util.concurrent.atomic.AtomicInteger();
            channel.basicConsume("analytics.training", false, "second-replica", new DefaultConsumer(channel) {
                @Override
                public void handleDelivery(String tag, com.rabbitmq.client.Envelope delivery,
                        com.rabbitmq.client.AMQP.BasicProperties properties, byte[] body) {
                    taken.incrementAndGet();
                }
            });

            // The management statistics are refreshed every few seconds.
            eventually(PATIENCE, () -> {
                JsonNode queue = broker("queues/%2F/analytics.training");
                assertThat(queue.path("consumers").asInt()).isEqualTo(2);
                assertThat(queue.path("consumer_details")).hasSize(2);
                assertThat(queue.path("consumer_details")).filteredOn(consumer -> consumer.path("active").asBoolean())
                        .hasSize(1);
                assertThat(queue.path("consumer_details"))
                        .filteredOn(consumer -> consumer.path("consumer_tag").asString().equals("second-replica"))
                        .hasSize(1).allSatisfy(consumer -> assertThat(consumer.path("active").asBoolean()).isFalse());
            });

            TrainingRun one = requests.request("it-key-0002", Dataset.REAL);
            TrainingRun other = requests.request("it-key-0003", Dataset.REAL);
            assertThat(one).isNotNull();
            eventually(PATIENCE, () -> {
                assertThat(runs.find(one.id())).map(TrainingRun::status).contains(Status.SUCCEEDED);
                assertThat(runs.find(other.id())).map(TrainingRun::status).contains(Status.SUCCEEDED);
            });
            assertThat(taken.get()).as("trainings handed to the replica that is not the active one").isZero();
        }
    }

    @Test
    void aMessageThatIsNotATrainingEndsInTheDeadLetterQueue() {
        assertThat(broker("queues/%2F/analytics.training.dlq").path("name").asString())
                .isEqualTo("analytics.training.dlq");
        rabbit.send("yawar.commands", "analytics.train",
                new Message("not json".getBytes(StandardCharsets.UTF_8), new MessageProperties()));

        Message aside = rabbit.receive("analytics.training.dlq", PATIENCE.toMillis());

        assertThat(aside).as("the message in analytics.training.dlq").isNotNull();
        assertThat(new String(aside.getBody(), StandardCharsets.UTF_8)).isEqualTo("not json");
        assertThat((Object) aside.getMessageProperties().getHeader("x-yawar-error")).isEqualTo("not a training command");
    }
}

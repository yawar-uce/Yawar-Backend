package ec.yawar.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.restassured.path.json.JsonPath;
import io.restassured.path.json.config.JsonPathConfig;
import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The ingestion path of the cold chain end to end (YAW-241, YAW-242): a logistics user registers a fridge through the
 * API Gateway, a sensor publishes over MQTT (Mosquitto, the sensor account), ms-cold-chain moves the readings through
 * Kafka into TimescaleDB, and the readings and the status come back through the gateway.
 *
 * <p>Needs the compose profile {@code coldchain} (the class is skipped without it; see {@link ColdChainApi}). A test
 * registers its own fridge with a random label and only looks at that fridge, so whatever earlier runs left in
 * {@code coldchain_db} is irrelevant. Fridges cannot be deleted through the API; they stay in the database like the donor
 * rows of the other e2e tests (see the README).
 */
@ExtendWith(E2eEnvironment.class)
class ColdChainIngestionE2E {

    private static final Duration WITHIN = Duration.ofSeconds(30);   // the documented bound of HU-14, used for every wait
    private static final Duration POLL = Duration.ofSeconds(1);      // 60 requests/minute per user at the gateway

    private static ColdChainConfig config;
    private static ColdChainApi api;

    @BeforeAll
    static void requireColdChain(E2eEnvironment.Stack stack) {
        config = ColdChainApi.requireOrSkip();
        api = new ColdChainApi(stack);
        api.awaitReachable(stack.newLogistics().token());
    }

    private record Sent(Instant at, double temperature) {
    }

    @Test
    void e2e_coldchain_readingsOverMqtt_showUpInTheReadingsAndTheFridgeStatus_eachStoredOnce(E2eEnvironment.Stack stack)
            throws Exception {
        String token = stack.newLogistics().token();
        String fridgeId = api.registerFridge(token, ColdChainApi.uniqueLabel("red cells"), "RED_CELLS");

        // A fridge nobody has heard from: no data, silent, no last reading.
        Response fresh = api.fridge(token, fridgeId);
        assertThat(fresh.statusCode()).isEqualTo(200);
        assertThat(fresh.<String>path("status")).isEqualTo("NO_DATA");
        assertThat(fresh.<Boolean>path("silent")).isTrue();
        assertThat(fresh.<Object>path("lastReading")).isNull();
        assertThat(((Number) fresh.path("tempMin")).doubleValue()).as("default range of red cells").isEqualTo(2.0);
        assertThat(((Number) fresh.path("tempMax")).doubleValue()).isEqualTo(6.0);

        // Five readings in range, ten seconds apart, the newest one at the moment of publishing (not some seconds in the
        // past): "fresh" then does not depend on the staleness limit of the service, whatever its setting. The third is
        // sent three times.
        Instant now = Instant.now();
        List<Sent> sent = new ArrayList<>();
        double[] temperatures = {3.8, 4.1, 4.4, 4.7, 5.0};
        for (int i = 0; i < temperatures.length; i++) {
            sent.add(new Sent(now.minusSeconds(40 - 10L * i), temperatures[i]));
        }
        try (MqttSensor sensor = new MqttSensor(config)) {
            for (Sent reading : sent) {
                sensor.publish(fridgeId, reading.at(), reading.temperature());
            }
            sensor.publish(fridgeId, sent.get(2).at(), sent.get(2).temperature());
            sensor.publish(fridgeId, sent.get(2).at(), sent.get(2).temperature());
        }

        Instant from = now.minus(Duration.ofMinutes(10));
        Instant to = now.plus(Duration.ofMinutes(1));
        await().atMost(WITHIN).pollInterval(POLL).pollInSameThread()
                .alias("the five readings reach GET /fridges/{id}/readings")
                .until(() -> api.readings(token, fridgeId, from, to).<Integer>path("total") >= 5);

        Response readings = api.readings(token, fridgeId, from, to);
        assertThat(readings.statusCode()).isEqualTo(200);
        assertThat(readings.<String>path("resolution")).isEqualTo("raw");
        assertThat(readings.<Integer>path("total")).as("the repeated reading is stored once").isEqualTo(5);
        // REST Assured reads JSON decimals as float by default: ask for double, the value the service stored.
        JsonPath exact = readings.jsonPath()
                .using(JsonPathConfig.jsonPathConfig().numberReturnType(JsonPathConfig.NumberReturnType.DOUBLE));
        List<String> measuredAt = exact.getList("readings.measuredAt");
        List<Double> temperature = exact.getList("readings.temperature");
        assertThat(measuredAt).hasSize(5);
        for (int i = 0; i < sent.size(); i++) {          // oldest first, as measured
            assertThat(OffsetDateTime.parse(measuredAt.get(i)).toInstant())
                    .isEqualTo(sent.get(i).at().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
            assertThat(temperature.get(i)).isEqualTo(sent.get(i).temperature());
        }

        // The dashboard side: in range, last reading is the newest, listed under IN_RANGE, counted in the summary.
        Response item = api.fridge(token, fridgeId);
        assertThat(item.<String>path("status")).isEqualTo("IN_RANGE");
        assertThat(item.<Boolean>path("silent")).isFalse();
        assertThat(item.<Object>path("openExcursion")).isNull();
        assertThat(((Number) item.path("lastReading.temperature")).doubleValue()).isEqualTo(5.0);
        assertThat(OffsetDateTime.parse(item.path("lastReading.measuredAt")).toInstant())
                .isEqualTo(sent.get(4).at().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        List<String> inRange = api.list(token, "IN_RANGE").path("items.id");
        assertThat(inRange).contains(fridgeId);
        Response summary = api.summary(token);
        assertThat(summary.statusCode()).isEqualTo(200);
        long counted = ((Number) summary.path("byStatus.inRange")).longValue()
                + ((Number) summary.path("byStatus.excursion")).longValue()
                + ((Number) summary.path("byStatus.noData")).longValue();
        assertThat(counted).as("the counts of one statement add up to the fleet")
                .isEqualTo(((Number) summary.path("fridges")).longValue());
        assertThat(((Number) summary.path("byStatus.inRange")).longValue()).isGreaterThanOrEqualTo(1);

        // Exactly once: the repeats are already absorbed; nothing arrives later that changes the count.
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(15)).pollInterval(POLL).pollInSameThread()
                .until(() -> api.readings(token, fridgeId, from, to).<Integer>path("total") == 5);
    }
}

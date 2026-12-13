package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-243 scenario 1 (HU-14 scenario 1, RF-29, RNF-04, QA-04): given a red-cell fridge whose sensor reports 8 degrees,
 * when the reading arrives, then the alert event ({@code ExcursionStarted}) reaches the broker within 30 seconds of the
 * moment that first out-of-range reading was sent, with the fridge, its label, the temperature and the start. The
 * quarantine event (TemperatureExcursionDetected, RF-30) is a different thing and comes only when the excursion exceeds
 * the allowed time.
 */
class Yaw243Sc1AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc1_theAlertEventReachesTheBrokerWithin30SecondsOfTheFirstOutOfRangeReading() throws Exception {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.started", "coldchain.excursion.detected");
        Instant start = T;

        publish(fridge, payload(start, 4.0));
        awaitReadings(fridge, 1);
        assertThat(excursions(fridge)).isEmpty();

        Instant firstOutOfRangeReadingSent = Instant.now();
        publish(fridge, payload(start.plusSeconds(10), 8.0));

        List<JsonNode> messages = messagesOf(queue, fridge, 1, 30_000);
        Duration latency = Duration.between(firstOutOfRangeReadingSent, Instant.now());
        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).get("eventType").asString()).isEqualTo("coldchain.excursion.started");
        assertThat(latency).isLessThan(Duration.ofSeconds(30));
        JsonNode payload = messages.get(0).get("payload");
        assertThat(payload.get("fridgeId").asString()).isEqualTo(fridge.toString());
        assertThat(payload.get("label").asString()).startsWith("Excursion ");
        assertThat(payload.get("temperature").asDouble()).isEqualTo(8.0);
        assertThat(Instant.parse(payload.get("startedAt").asString())).isEqualTo(start.plusSeconds(10));
        assertThat(payload.get("detectedLate").asBoolean()).isFalse();
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "OPEN");
        // Not yet: the allowed time has not passed, so nothing asks to quarantine.
        assertThat(outbox("coldchain.excursion.detected", fridge)).isZero();

        publish(fridge, payload(start.plusSeconds(25), 8.1));
        publish(fridge, payload(start.plusSeconds(40), 8.2));

        List<JsonNode> later = messagesOf(queue, fridge, 1, 30_000);
        assertThat(later).hasSize(1);
        assertThat(later.get(0).get("eventType").asString()).isEqualTo("coldchain.excursion.detected");
        assertThat(later.get(0).at("/payload/allowedSeconds").asLong()).isEqualTo(30);
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(allPublished(fridge)).isTrue());
    }
}

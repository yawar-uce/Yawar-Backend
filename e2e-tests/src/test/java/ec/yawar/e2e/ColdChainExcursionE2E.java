package ec.yawar.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * HU-14 / RF-29 and HU-15 / RF-30 end to end: a fridge goes out of range, the dashboard shows the excursion within the
 * documented 30 seconds, the excursion is in the history, the alert is raised exactly once, and the fridge comes back.
 *
 * <p>The sensor is the test (see {@link MqttSensor}): the readings carry timestamps the test chooses, so the allowed time
 * (30 s of sensor time) is crossed without waiting for it, and the expected start, end and duration are exact.
 *
 * <p><b>What "the alert" is here.</b> Two points, the strongest the running stack allows:
 * <ol>
 *   <li>Always: the events {@code coldchain.excursion.started} (the alert), {@code .detected} (the quarantine trigger)
 *       and {@code .closed} (the resolved alert) on RabbitMQ, read through a queue of the test bound to
 *       {@code yawar.events}: each exactly once, with the documented envelope, and no personal data in the payload.</li>
 *   <li>When n8n consumes {@code n8n.coldchain-alerts} (compose profile {@code automation}, mail to Mailpit): the mail
 *       "Yawar ALERT: ... out of range" arrives exactly once and, after the recovery, "Yawar resolved: ..." exactly once.
 *       Without n8n that leg is not asserted (the test says so) unless {@code E2E_REQUIRE_ALERT_MAIL=true}, which makes
 *       its absence a failure. The workflow's own logic (dedupe, wording, routing) is covered by
 *       {@code node --test deploy/n8n/*.test.mjs}. "Exactly once" for a mail means: once it has arrived, the count stays
 *       at 1 for {@link #MAIL_SETTLE} (held by Awaitility, not slept). A duplicate that n8n would send later than that
 *       window (a redelivery after a failed execution comes back at once, up to the queue's delivery limit; one after
 *       the loss of its dedupe memory needs a wiped volume) is not seen here; the retry and dedupe behaviour is covered
 *       by those node tests.</li>
 * </ol>
 */
@ExtendWith(E2eEnvironment.class)
class ColdChainExcursionE2E {

    /** HU-14: the alert within 30 s of the reading arriving. Also the bound used for every other wait of the class. */
    private static final Duration WITHIN = Duration.ofSeconds(30);
    private static final Duration POLL = Duration.ofSeconds(1);   // 60 requests/minute per user at the gateway
    private static final Duration SETTLE = Duration.ofSeconds(3);
    /** How long the count of a mail must stay at 1 after it arrived (a failed n8n execution is redelivered at once). */
    private static final Duration MAIL_SETTLE = Duration.ofSeconds(10);

    /** The documented fields of the three payloads; an event with anything else (an e-mail, a name) fails the contract. */
    private static final Set<String> STARTED_FIELDS = Set.of("excursionId", "fridgeId", "label", "locationId", "startedAt",
            "temperature", "rangeMin", "rangeMax", "detectedAt", "detectedLate");
    private static final Set<String> DETECTED_FIELDS = Set.of("excursionId", "fridgeId", "label", "locationId", "startedAt",
            "exceededAt", "allowedSeconds", "temperature", "rangeMin", "rangeMax", "detectedAt", "detectedLate");
    private static final Set<String> CLOSED_FIELDS = Set.of("excursionId", "fridgeId", "label", "locationId", "startedAt",
            "endedAt", "durationSeconds", "exceededAllowedTime", "minTemperature", "maxTemperature");

    private static ColdChainConfig config;
    private static ColdChainApi api;

    @BeforeAll
    static void requireColdChain(E2eEnvironment.Stack stack) {
        config = ColdChainApi.requireOrSkip();
        api = new ColdChainApi(stack);
        api.awaitReachable(stack.newLogistics().token());
    }

    private static Instant ms(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS);
    }

    private static Instant instant(Object isoString) {
        return OffsetDateTime.parse((String) isoString).toInstant();
    }

    @Test
    void e2e_hu14_outOfRangeReadings_showAsExcursionWithin30s_alertOnce_thenRecoveryClosesIt(E2eEnvironment.Stack stack)
            throws Exception {
        String token = stack.newLogistics().token();
        String label = ColdChainApi.uniqueLabel("alert");
        String fridgeId = api.registerFridge(token, label, "RED_CELLS");      // 2 to 6 degrees
        String alertSubject = "Yawar ALERT: " + label + " out of range";
        String resolvedSubject = "Yawar resolved: " + label + " back in range";
        MailpitClient mail = config.mailpitUrl() == null ? null : new MailpitClient(config.mailpitUrl());

        try (RabbitTap tap = new RabbitTap(config); MqttSensor sensor = new MqttSensor(config)) {
            tap.open();   // inside the try: a failed binding still deletes the queue (close)
            if (config.requireAlertMail()) {
                assertThat(mail).as("E2E_REQUIRE_ALERT_MAIL=true needs Mailpit (MAILPIT_URL is 'none')").isNotNull();
                // n8n starts its trigger a little after it reports healthy: wait for the consumer instead of guessing.
                await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofSeconds(2)).pollInSameThread()
                        .alias("n8n consumes " + RabbitTap.N8N_QUEUE + " (compose profile automation)")
                        .until(tap::n8nIsConsuming);
            }
            boolean n8n = mail != null && tap.n8nIsConsuming();
            if (!n8n) {
                System.out.println("E2E NOTE: n8n is not consuming " + RabbitTap.N8N_QUEUE + ": the alert is asserted on "
                        + "the RabbitMQ events only, not as a mail in Mailpit");
            }

            // In range, then out of range for 40 s of sensor time (the allowed time is 30 s), the last one just now.
            Instant now = Instant.now();
            Instant firstOut = ms(now.minusSeconds(70));
            Instant lastOut = ms(now.minusSeconds(30));
            sensor.publish(fridgeId, ms(now.minusSeconds(100)), 4.0);
            sensor.publish(fridgeId, firstOut, 8.5);
            sensor.publish(fridgeId, lastOut, 9.0);
            Instant published = Instant.now();

            // The dashboard shows it within 30 s of the readings arriving.
            await().atMost(WITHIN).pollInterval(POLL).pollInSameThread()
                    .alias("GET /fridges/{id} shows EXCURSION with the allowed time exceeded")
                    .until(() -> {
                        Response item = api.fridge(token, fridgeId);
                        return "EXCURSION".equals(item.path("status"))
                                && Boolean.TRUE.equals(item.path("openExcursion.exceededAllowedTime"));
                    });
            assertThat(Duration.between(published, Instant.now())).as("HU-14: within 30 s").isLessThan(WITHIN);

            Response item = api.fridge(token, fridgeId);
            String excursionId = item.path("openExcursion.id");
            assertThat(excursionId).isNotBlank();
            assertThat(instant(item.path("openExcursion.startedAt"))).as("starts at the first out-of-range reading")
                    .isEqualTo(firstOut);
            assertThat(((Number) item.path("lastReading.temperature")).doubleValue()).isEqualTo(9.0);
            assertThat(api.list(token, "EXCURSION").<List<String>>path("items.id")).contains(fridgeId);
            assertThat(((Number) api.summary(token).path("openExcursions")).longValue()).isGreaterThanOrEqualTo(1);

            // The history already has it, open.
            Response open = api.excursions(token, fridgeId);
            assertThat(open.statusCode()).isEqualTo(200);
            assertThat(open.<Integer>path("total")).isEqualTo(1);
            assertThat(open.<String>path("items[0].id")).isEqualTo(excursionId);
            assertThat(open.<String>path("items[0].status")).isEqualTo("OPEN");

            // The events: the alert and the quarantine trigger, once each, nothing closed yet.
            await().atMost(WITHIN).pollInterval(POLL).pollInSameThread().alias("started and detected on RabbitMQ")
                    .until(() -> !tap.of(fridgeId, "coldchain.excursion.started").isEmpty()
                            && !tap.of(fridgeId, "coldchain.excursion.detected").isEmpty());
            RabbitTap.Event started = tap.of(fridgeId, "coldchain.excursion.started").get(0);
            RabbitTap.Event detected = tap.of(fridgeId, "coldchain.excursion.detected").get(0);
            assertEnvelope(started, excursionId, 1);
            assertEnvelope(detected, excursionId, 2);
            assertFields(started, STARTED_FIELDS);
            assertFields(detected, DETECTED_FIELDS);
            assertThat(started.payload()).containsEntry("label", label).containsEntry("detectedLate", false);
            assertThat(((Number) started.payload().get("temperature")).doubleValue()).isEqualTo(8.5);
            assertThat(((Number) started.payload().get("rangeMin")).doubleValue()).isEqualTo(2.0);
            assertThat(((Number) started.payload().get("rangeMax")).doubleValue()).isEqualTo(6.0);
            assertThat(instant(started.payload().get("startedAt"))).isEqualTo(firstOut);
            assertThat(instant(detected.payload().get("exceededAt"))).isEqualTo(lastOut);
            assertThat(((Number) detected.payload().get("allowedSeconds")).intValue()).isEqualTo(30);

            if (n8n) {
                await().atMost(WITHIN).pollInterval(POLL).pollInSameThread().alias("the alert mail in Mailpit")
                        .until(() -> mail.count(alertSubject) >= 1);
                await().during(MAIL_SETTLE).atMost(MAIL_SETTLE.plus(WITHIN)).pollInterval(POLL).pollInSameThread()
                        .alias("the alert mail stays exactly one").until(() -> mail.count(alertSubject) == 1);
                assertThat(mail.count(resolvedSubject)).as("no 'resolved' mail before the recovery").isZero();
            }

            // Recovery: the first reading back in range closes it.
            Instant recovered = ms(Instant.now());
            sensor.publish(fridgeId, recovered, 4.5);
            await().atMost(WITHIN).pollInterval(POLL).pollInSameThread()
                    .alias("the excursion is CLOSED in the history")
                    .until(() -> "CLOSED".equals(api.excursions(token, fridgeId).path("items[0].status")));

            Response history = api.excursions(token, fridgeId);
            assertThat(history.<Integer>path("total")).as("one excursion, not two").isEqualTo(1);
            assertThat(history.<String>path("items[0].id")).isEqualTo(excursionId);
            assertThat(instant(history.path("items[0].startedAt"))).isEqualTo(firstOut);
            assertThat(instant(history.path("items[0].endedAt"))).isEqualTo(recovered);
            assertThat(history.<Boolean>path("items[0].exceededAllowedTime")).isTrue();
            assertThat(((Number) history.path("items[0].durationSeconds")).longValue())
                    .isEqualTo(Duration.between(firstOut, recovered).toSeconds());
            Response back = api.fridge(token, fridgeId);
            assertThat(back.<String>path("status")).isEqualTo("IN_RANGE");
            assertThat(back.<Object>path("openExcursion")).isNull();

            await().atMost(WITHIN).pollInterval(POLL).pollInSameThread().alias("closed on RabbitMQ")
                    .until(() -> !tap.of(fridgeId, "coldchain.excursion.closed").isEmpty());
            RabbitTap.Event closed = tap.of(fridgeId, "coldchain.excursion.closed").get(0);
            assertEnvelope(closed, excursionId, 3);
            assertFields(closed, CLOSED_FIELDS);
            assertThat(closed.payload()).containsEntry("exceededAllowedTime", true);
            assertThat(instant(closed.payload().get("endedAt"))).isEqualTo(recovered);
            assertThat(((Number) closed.payload().get("maxTemperature")).doubleValue()).isEqualTo(9.0);
            assertThat(((Number) closed.payload().get("minTemperature")).doubleValue()).isEqualTo(8.5);

            if (n8n) {
                await().atMost(WITHIN).pollInterval(POLL).pollInSameThread().alias("the resolved mail in Mailpit")
                        .until(() -> mail.count(resolvedSubject) >= 1);
                await().during(MAIL_SETTLE).atMost(MAIL_SETTLE.plus(WITHIN)).pollInterval(POLL).pollInSameThread()
                        .alias("the resolved mail stays exactly one").until(() -> mail.count(resolvedSubject) == 1);
            }

            // The sensor repeats its last readings (a retransmission): nothing new may be published or mailed. Held for
            // a settle period, not slept: the polling keeps asserting the counts.
            sensor.publish(fridgeId, lastOut, 9.0);
            sensor.publish(fridgeId, recovered, 4.5);
            await().during(SETTLE).atMost(Duration.ofSeconds(20)).pollInterval(POLL).pollInSameThread()
                    .alias("every event and every mail exactly once").until(() -> {
                        boolean once = tap.of(fridgeId, "coldchain.excursion.started").size() == 1
                                && tap.of(fridgeId, "coldchain.excursion.detected").size() == 1
                                && tap.of(fridgeId, "coldchain.excursion.closed").size() == 1
                                && api.excursions(token, fridgeId).<Integer>path("total") == 1;
                        return n8n ? once && mail.count(alertSubject) == 1 && mail.count(resolvedSubject) == 1 : once;
                    });
        } finally {
            if (mail != null) {
                mail.delete(alertSubject);
                mail.delete(resolvedSubject);
            }
        }
    }

    /** Exactly the documented fields; {@code demo}, the flag of a demonstration fridge (YAW-296), may come with them. */
    private static void assertFields(RabbitTap.Event event, Set<String> documented) {
        Set<String> fields = new HashSet<>(event.payload().keySet());
        fields.remove("demo");
        assertThat(fields).isEqualTo(documented);
        assertThat(event.payload().getOrDefault("demo", false)).as("a real fridge").isEqualTo(false);
    }

    private static void assertEnvelope(RabbitTap.Event event, String excursionId, int version) {
        Map<String, Object> envelope = event.envelope();
        assertThat(envelope.get("eventType")).isEqualTo(event.routingKey());
        assertThat(envelope.get("producer")).isEqualTo("ms-cold-chain");
        assertThat(envelope.get("aggregateId")).isEqualTo(excursionId);
        assertThat(((Number) envelope.get("aggregateVersion")).intValue()).isEqualTo(version);
        assertThat(((Number) envelope.get("schemaVersion")).intValue()).isEqualTo(1);
        assertThat(envelope.get("eventId")).isNotNull();
        assertThat((String) envelope.get("correlationId")).isNotBlank();
        assertThat(event.payload().get("excursionId")).isEqualTo(excursionId);
    }
}

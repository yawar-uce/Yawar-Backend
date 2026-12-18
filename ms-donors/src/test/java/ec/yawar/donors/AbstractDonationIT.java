package ec.yawar.donors;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import ec.yawar.donors.application.EligibilityService;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.BaseConsumer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the tests of the donation consumer share. {@link #deliver} hands a message to the real consumer in this JVM
 * (the platform's inbox, transaction and retry rules apply), which keeps the acceptance tests independent of the broker;
 * the tests that need the broker publish to it. Each test uses donors of its own and looks only at them, because the
 * database (and the queue) are shared by every cached Spring context.
 */
abstract class AbstractDonationIT extends AbstractDonorsIT {

    static final String ME = "/api/v1/donors/me";
    static final String EVENT = "donors.eligibility.changed";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired EnvelopeCodec codec;
    @Autowired List<BaseConsumer> consumers;
    @Autowired EligibilityService eligibility;

    /** A donor of the given sex ({@code null}: not told), registered through the API: version 1 once it has a sex. */
    Registered donor(String sex) throws Exception {
        UUID sub = UUID.randomUUID();
        String body = mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.id"));
        if (sex != null) {
            save(sub, 0, "{\"birthDate\":\"1996-03-14\",\"sex\":\"%s\"}".formatted(sex)).andExpect(status().isOk());
        }
        return new Registered(sub, id);
    }

    record Registered(UUID sub, UUID id) {
    }

    ResultActions save(UUID sub, long version, String body) throws Exception {
        return mvc.perform(put(ME).with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** DonationRecorded as ms-appointments publishes it; the envelope's aggregate is the appointment. */
    Envelope donation(UUID eventId, UUID donor, LocalDate date) {
        UUID appointment = UUID.randomUUID();
        ObjectNode payload = JSON.createObjectNode();
        payload.put("donationId", UUID.randomUUID().toString());
        payload.put("appointmentId", appointment.toString());
        payload.put("donorId", donor.toString());
        payload.put("pointId", UUID.randomUUID().toString());
        payload.put("donatedAt", date.atTime(15, 0).toInstant(java.time.ZoneOffset.ofHours(-5)).toString());
        payload.put("date", date.toString());
        return new Envelope(eventId, "appointments.donation.recorded", appointment.toString(), 1, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }

    Envelope donation(UUID donor, LocalDate date) {
        return donation(UUID.randomUUID(), donor, date);
    }

    Message message(Envelope envelope) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), props);
    }

    BaseConsumer consumer() {
        return consumers.stream().filter(c -> "donors.donations".equals(c.queue())).findFirst().orElseThrow();
    }

    void deliver(Envelope envelope) {
        consumer().onMessage(message(envelope));
    }

    /** The snapshots of a donor, oldest version first. */
    List<Map<String, Object>> snapshots(UUID donor) {
        return jdbc.sql("SELECT aggregate_version, payload::text AS payload FROM outbox "
                        + "WHERE aggregate_id = ? AND event_type = ? ORDER BY aggregate_version, created_at")
                .params(donor.toString(), EVENT).query().listOfRows();
    }

    List<Long> snapshotVersions(UUID donor) {
        return snapshots(donor).stream().map(r -> ((Number) r.get("aggregate_version")).longValue()).toList();
    }

    Map<String, Object> stored(UUID donor) {
        return jdbc.sql("SELECT eligible, next_eligible_date, version FROM donor WHERE id = ?").param(donor).query()
                .singleRow();
    }

    long version(UUID donor) {
        return ((Number) stored(donor).get("version")).longValue();
    }

    LocalDate lastDonation(UUID donor) {
        return jdbc.sql("SELECT donation_date FROM last_donation WHERE donor_id = ?").param(donor)
                .query(LocalDate.class).optional().orElse(null);
    }

    long inboxRows(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ? AND consumer = 'donors.donations'")
                .param(eventId).query(Long.class).single();
    }

    static String payloadOf(Map<String, Object> snapshot, String path) {
        Object value = JsonPath.read((String) snapshot.get("payload"), path);
        return value == null ? null : value.toString();
    }

    /** Runs the calls at the same moment and returns their results in order. */
    static <T> List<T> atOnce(List<Callable<T>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<T>> running = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> result : running) {
                results.add(result.get());
            }
            return results;
        }
    }
}

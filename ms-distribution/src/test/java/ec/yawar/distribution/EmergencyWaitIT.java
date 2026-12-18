package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.distribution.domain.Priority;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * How long an EMERGENCY waits until its reserve reaches the queue of ms-inventory, with the timers running at their
 * defaults, a backlog of ROUTINE requests and every place in flight taken. The test plays ms-inventory: it reads one
 * command at a time and needs 100 ms for each.
 */
@TestPropertySource(properties = "yawar.distribution.dispatcher.enabled=true")
@DirtiesContext
class EmergencyWaitIT extends AbstractDistributionIT {

    private static final Logger log = LoggerFactory.getLogger(EmergencyWaitIT.class);
    private static final int BACKLOG = 60;
    private static final int EMERGENCIES = 5;
    /** Generous for a busy machine; the measured values are in the README. */
    private static final Duration LIMIT = Duration.ofSeconds(5);

    @Autowired AmqpAdmin admin;

    @Test
    void anEmergencyOvertakesTheBacklogInAboutASecond() throws Exception {
        admin.purgeQueue("inventory.commands");
        Map<UUID, Long> arrivedAt = new ConcurrentHashMap<>();
        AtomicBoolean open = new AtomicBoolean(true);
        Thread inventory = Thread.ofVirtual().start(() -> answerReserves(arrivedAt, open));
        try {
            for (int i = 0; i < BACKLOG; i++) {
                moveClockTo(NOW.plusMillis(i));
                create("quito-hcam", Priority.ROUTINE);
            }
            List<Long> waits = new ArrayList<>();
            for (int i = 0; i < EMERGENCIES; i++) {
                long created = System.nanoTime();
                UUID emergency = create("quito-hcam", Priority.EMERGENCY);
                while (!arrivedAt.containsKey(emergency) && System.nanoTime() - created < PATIENCE.toNanos()) {
                    Thread.sleep(5);
                }
                assertThat(arrivedAt).containsKey(emergency);
                waits.add(Duration.ofNanos(arrivedAt.get(emergency) - created).toMillis());
            }
            int served = arrivedAt.size();
            log.info("EMERGENCY waits (ms) with {} ROUTINE ahead: {}; {} reserves sent in all", BACKLOG, waits, served);

            assertThat(served).as("the backlog was still waiting when the last one left")
                    .isLessThan(BACKLOG + EMERGENCIES);
            assertThat(waits).allSatisfy(wait -> assertThat(wait).isLessThan(LIMIT.toMillis()));
        } finally {
            open.set(false);
            inventory.join();
        }
    }

    private void answerReserves(Map<UUID, Long> arrivedAt, AtomicBoolean open) {
        while (open.get()) {
            Message message = rabbit.receive("inventory.commands", 100);
            if (message == null) {
                continue;
            }
            JsonNode payload = codec.read(message.getBody()).payload();
            UUID request = UUID.fromString(payload.path("requestId").asString());
            arrivedAt.put(request, System.nanoTime());
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            publish(reservationRejected(request, UUID.fromString(payload.path("reservationId").asString())));
        }
    }
}

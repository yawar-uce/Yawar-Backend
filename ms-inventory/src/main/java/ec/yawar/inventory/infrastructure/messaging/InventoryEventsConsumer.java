package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.inventory.application.UnitLifecycleService;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The events of other services that change the inventory (C-02: events, never REST):
 * <ul>
 *   <li>{@code appointments.donation.recorded} (ms-appointments) → one unit in QUARANTINE;</li>
 *   <li>{@code coldchain.excursion.detected} (ms-cold-chain; it is published when the excursion exceeds the allowed
 *       time) → the AVAILABLE and RESERVED units of that fridge are quarantined, or discarded when
 *       {@code yawar.inventory.cold-chain.action=DISCARD};</li>
 *   <li>{@code coldchain.excursion.closed} with {@code exceededAllowedTime=true} → the same, for the case in which
 *       the {@code detected} event never arrived. Doing it twice changes nothing.</li>
 * </ul>
 *
 * <p>Idempotent twice over: the platform's inbox drops a redelivered {@code eventId} (the handler runs in the inbox
 * transaction), and the effects are idempotent by themselves — one unit per donation (unique index), and blocking a
 * fridge finds no unit left to block. Only event ids and counts are logged.
 */
@Component
class InventoryEventsConsumer extends BaseConsumer {

    static final String QUEUE = "inventory.events";
    static final String DONATION_RECORDED = "appointments.donation.recorded";
    static final String EXCURSION_DETECTED = "coldchain.excursion.detected";
    static final String EXCURSION_CLOSED = "coldchain.excursion.closed";

    private static final Logger log = LoggerFactory.getLogger(InventoryEventsConsumer.class);

    private final UnitLifecycleService units;

    InventoryEventsConsumer(ConsumerSupport support, UnitLifecycleService units) {
        super(support);
        this.units = units;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payloads payload = Payloads.of(envelope);
        switch (envelope.eventType()) {
            case DONATION_RECORDED -> donationRecorded(envelope, payload);
            case EXCURSION_DETECTED -> block(envelope, payload);
            case EXCURSION_CLOSED -> {
                if (payload.optionalBoolean("exceededAllowedTime")) {
                    block(envelope, payload);
                }
            }
            default -> throw new NonRetryableMessageException("unexpected event type on " + QUEUE);
        }
    }

    private void donationRecorded(Envelope envelope, Payloads payload) {
        UUID donationId = payload.uuid("donationId");
        UUID donorId = payload.uuid("donorId");
        UUID pointId = payload.uuid("pointId");
        Instant donatedAt = payload.instant("donatedAt");
        boolean created = units.registerFromDonation(donationId, donorId, pointId, donatedAt).isPresent();
        log.info("Donation event {}: unit {}", envelope.eventId(), created ? "registered" : "already existed");
    }

    private void block(Envelope envelope, Payloads payload) {
        int changed = units.blockFridge(payload.uuid("fridgeId"), payload.uuid("excursionId"));
        log.info("Excursion event {} ({}): {} unit(s) blocked", envelope.eventId(), envelope.eventType(), changed);
    }
}

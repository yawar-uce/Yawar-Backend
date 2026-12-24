package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.application.recipient.FollowDonors;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Keeps the donors of this service up to date with the events of ms-donors (C-05). */
@Component
class DonorEventsConsumer extends BaseConsumer {

    static final String QUEUE = "notifications.donors";
    static final String REGISTERED = "donors.donor.registered";
    static final String GRANTED = "donors.consent.granted";
    static final String REVOKED = "donors.consent.revoked";
    static final String ELIGIBILITY = "donors.eligibility.changed";

    private static final String COMMUNICATIONS = "COMMUNICATIONS";
    private static final String DATA_PROCESSING = "DATA_PROCESSING";

    private final FollowDonors donors;
    private final Messages messages;

    DonorEventsConsumer(ConsumerSupport support, FollowDonors donors, Messages messages) {
        super(support);
        this.donors = donors;
        this.messages = messages;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payload payload = Payload.of(envelope);
        UUID donor = payload.id("donorId");
        long version = envelope.aggregateVersion();
        switch (envelope.eventType()) {
            case REGISTERED -> {
                boolean granted = payload.body().path("consentPurposes").valueStream()
                        .anyMatch(p -> COMMUNICATIONS.equals(p.asString()));
                donors.change(donor, r -> r.withCommunications(granted, version));
            }
            case GRANTED, REVOKED -> consent(payload.text("purpose"), donor, version,
                    GRANTED.equals(envelope.eventType()));
            case ELIGIBILITY -> {
                String user = payload.optionalText("userId");
                boolean eligible = payload.flag("eligible");
                if (donors.change(donor, r -> r.withEligibility(user, eligible, version))) {
                    messages.toDonor(envelope.eventId().toString(), donor, Texts.canDonateAgain());
                }
            }
            default -> throw payload.invalid("eventType");
        }
    }

    private void consent(String purpose, UUID donor, long version, boolean granted) {
        if (COMMUNICATIONS.equals(purpose)) {
            donors.change(donor, r -> r.withCommunications(granted, version));
        } else if (DATA_PROCESSING.equals(purpose) && !granted) {
            // It can only be revoked by deleting the account (ADR-047).
            donors.change(donor, r -> r.erase());
        }
    }
}

package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.donors.application.DonorNotFoundException;
import ec.yawar.donors.application.RecordDonationUseCase;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Feeds the last donation date and the eligibility of the donor from {@code appointments.donation.recorded} (RN-01,
 * ADR-052). The platform runs {@link #handle} in the same transaction as the idempotent inbox insert, so an event
 * delivered again is acknowledged without effect, and a failure (a lock that could not be taken, a deadlock) rolls
 * back the inbox row with the rest and goes through the retry queue, the dead-letter queue after 5 attempts. A message
 * that can never succeed (it does not fit the contract, names no donor, is dated in the future) is dead-lettered at
 * once. Nothing personal is logged: only the event id and the outcome.
 */
@Component
public class DonationRecordedConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "donors.donations";

    private static final Logger log = LoggerFactory.getLogger(DonationRecordedConsumer.class);

    private final RecordDonationUseCase recordDonation;

    DonationRecordedConsumer(ConsumerSupport support, RecordDonationUseCase recordDonation) {
        super(support);
        this.recordDonation = recordDonation;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        DonationRecordedMessage message = DonationRecordedMessage.from(envelope);
        try {
            RecordDonationUseCase.Outcome outcome = recordDonation.execute(new DonorId(message.donorId()),
                    message.donationId(), message.date());
            log.debug("Donation event {} {}", envelope.eventId(), outcome);
        } catch (DonorNotFoundException e) {
            throw new NonRetryableMessageException("donation of a donor that does not exist");
        } catch (RecordDonationUseCase.InvalidDonationException e) {
            throw new NonRetryableMessageException("donation dated in the future");
        }
    }
}

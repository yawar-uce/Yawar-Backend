package ec.yawar.notifications.application.recipient;

import ec.yawar.notifications.application.request.RetainedContacts;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applies what an event of ms-donors says to the donor it is about, one event at a time for each donor. */
@Service
public class FollowDonors {

    private final RecipientStore recipients;
    private final List<DonorData> data;
    private final RetainedContacts retained;

    FollowDonors(RecipientStore recipients, List<DonorData> data, RetainedContacts retained) {
        this.recipients = recipients;
        this.data = data;
        this.retained = retained;
    }

    /** @return whether the donor has to be told that they can donate again */
    @Transactional
    public boolean change(UUID donorId, UnaryOperator<Recipient> change) {
        Recipient before = recipients.lock(donorId);
        Recipient after = change.apply(before);
        if (!after.equals(before)) {
            recipients.save(after);
        }
        if (after.erased() && !before.erased()) {
            retained.accountDeleted(donorId);
            data.forEach(d -> d.erase(donorId));
        }
        return after.canDonateAgainSince(before);
    }
}

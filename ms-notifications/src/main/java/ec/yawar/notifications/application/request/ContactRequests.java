package ec.yawar.notifications.application.request;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.RefusedException;
import ec.yawar.notifications.application.RefusedException.Refusal;
import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Asks a donor to contact the blood bank. The text is fixed and does not depend on the consent of communications. */
@Service
public class ContactRequests {

    /** REACHABLE: outside the app too. UNREACHABLE: the account was deleted and nothing was kept. UNKNOWN: no event told us of the donor. */
    public enum Reachability {
        REACHABLE, IN_APP_ONLY, UNREACHABLE, UNKNOWN
    }

    private final ContactRequestStore requests;
    private final RecipientStore recipients;
    private final ContactStore contacts;
    private final RetainedContacts retained;
    private final Messages messages;
    private final String bloodBank;
    private final Clock clock;

    ContactRequests(ContactRequestStore requests, RecipientStore recipients, ContactStore contacts,
            RetainedContacts retained, Messages messages,
            @Value("${yawar.notifications.blood-bank-contact}") String bloodBank, Clock clock) {
        this.requests = requests;
        this.recipients = recipients;
        this.contacts = contacts;
        this.retained = retained;
        this.messages = messages;
        this.bloodBank = bloodBank;
        this.clock = clock;
    }

    @Transactional
    public ContactRequest ask(UUID donorId, String requestedBy, String key) {
        Optional<ContactRequest> before = requests.find(requestedBy, key);
        if (before.isPresent()) {
            return sameDonor(before.get(), donorId);
        }
        switch (reachability(donorId)) {
            case UNKNOWN -> throw new RefusedException(Refusal.DONOR_NOT_FOUND);
            case UNREACHABLE -> throw new RefusedException(Refusal.DONOR_NOT_REACHABLE);
            default -> { }
        }
        UUID id = UUID.randomUUID();
        if (requests.add(id, donorId, requestedBy, key, clock.instant())) {
            Message message = Texts.contactBloodBank(bloodBank);
            if (recipients.lock(donorId).erased()) {
                retained.used(id, donorId, requestedBy);
                messages.toFormerDonor(ContactRequest.source(id), donorId, message);
            } else {
                messages.toDonor(ContactRequest.source(id), donorId, message);
            }
        }
        return sameDonor(requests.find(requestedBy, key).orElseThrow(), donorId);
    }

    private static ContactRequest sameDonor(ContactRequest request, UUID donorId) {
        if (!request.donorId().equals(donorId)) {
            throw new RefusedException(Refusal.IDEMPOTENCY_KEY_REUSED);
        }
        return request;
    }

    @Transactional(readOnly = true)
    public Page<ContactRequest> page(UUID donorId, int page, int size) {
        return requests.page(donorId, page, size);
    }

    @Transactional(readOnly = true)
    public Reachability reachability(UUID donorId) {
        Recipient donor = recipients.find(donorId);
        if (donor.erased()) {
            return retained.find(donorId).isPresent() ? Reachability.REACHABLE : Reachability.UNREACHABLE;
        }
        if (donor.equals(Recipient.unknown(donorId))) {
            return Reachability.UNKNOWN;
        }
        return contacts.find(donorId).effectiveChannel() == null ? Reachability.IN_APP_ONLY : Reachability.REACHABLE;
    }
}

package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.contact.InvitationStop;
import ec.yawar.notifications.application.contact.OptOutStore;
import ec.yawar.notifications.application.invitation.InvitationOutcome;
import ec.yawar.notifications.application.invitation.InvitationOutcomes;
import ec.yawar.notifications.application.recipient.DonorData;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.application.request.RetainedContacts;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What happens to a delivery before and after it is sent. Each step is a short transaction; sending is in none. The
 * end of an invitation of a campaign is told to ms-campaigns alone, and only when nothing else can happen to it: the
 * events of the other messages name the donor, and these would say who was invited.
 */
@Service
@Order(Ordered.HIGHEST_PRECEDENCE)
public class Deliveries implements DonorData {

    /** Telegram has the email behind it, so it gives up sooner. */
    private static final Map<Channel, Integer> TRIES = Map.of(Channel.TELEGRAM, 3, Channel.EMAIL, 5);
    private static final Duration FIRST_WAIT = Duration.ofSeconds(30);
    private static final int WAIT_FACTOR = 4;
    private static final String EXPIRED = "EXPIRED";
    private static final double JITTER = 0.2;
    /** Longer than any call: after it another replica takes the message of one that died. */
    private static final Duration HELD = Duration.ofMinutes(1);
    /** These go out only with the consent COMMUNICATIONS, looked at again when they are sent. */
    private static final Set<Kind> NEEDS_CONSENT = Set.of(Kind.CAN_DONATE_AGAIN, Kind.CAMPAIGN_INVITATION);

    private final DeliveryStore store;
    private final RecipientStore recipients;
    private final ContactStore contacts;
    private final OptOutStore optOuts;
    private final InvitationStop stop;
    private final RetainedContacts retained;
    private final DeliveryEvents events;
    private final InvitationOutcomes invitations;
    private final Clock clock;

    Deliveries(DeliveryStore store, RecipientStore recipients, ContactStore contacts, OptOutStore optOuts,
            InvitationStop stop, RetainedContacts retained, DeliveryEvents events, InvitationOutcomes invitations,
            Clock clock) {
        this.store = store;
        this.recipients = recipients;
        this.contacts = contacts;
        this.optOuts = optOuts;
        this.stop = stop;
        this.retained = retained;
        this.events = events;
        this.invitations = invitations;
        this.clock = clock;
    }

    /**
     * @param address  null when the donor has none for that channel any more
     * @param stopCode the code that stops the invitations of campaigns, new for this try; null when it is not one
     */
    record Ready(Delivery delivery, String address, String stopCode) {
    }

    /**
     * In the transaction of the message. Without an address the message is only in the inbox.
     *
     * @return whether there is a channel to send it by
     */
    @Transactional
    public boolean add(String source, UUID notificationId, UUID donorId, Kind kind, Instant expiresAt) {
        Channel channel = contact(recipients.find(donorId), kind).map(Contact::effectiveChannel).orElse(null);
        if (channel != null) {
            store.add(source, notificationId, donorId, kind, channel, expiresAt, clock.instant());
        }
        return channel != null;
    }

    /**
     * The account is being deleted: the invitations that still wait end here, before the deliveries lose their donor.
     * That is why this one is the first to hear of it.
     */
    @Override
    @Transactional
    public void erase(UUID donorId) {
        store.pendingSources(donorId, Kind.CAMPAIGN_INVITATION)
                .forEach(source -> invitations.end(source, InvitationOutcome.SKIPPED_CONSENT));
    }

    @Transactional
    public void cancelBySource(UUID donorId, String source) {
        store.cancelBySource(donorId, source);
    }

    /** The next one to send. The consent and the account are looked at again now, not when the message was written. */
    @Transactional
    Optional<Ready> next(Channel channel) {
        Instant now = clock.instant();
        while (true) {
            Optional<Delivery> taken = store.take(channel, now, now.plus(HELD));
            if (taken.isEmpty()) {
                return Optional.empty();
            }
            Delivery delivery = taken.get();
            if (delivery.expiresAt() != null && !delivery.expiresAt().isAfter(now)) {
                if (store.failed(delivery.id(), delivery.attempts(), EXPIRED)) {
                    events.failed(delivery, EXPIRED);
                }
                continue;
            }
            Recipient donor = recipients.find(delivery.donorId());
            Optional<Contact> contact = contact(donor, delivery.message().kind());
            if (contact.isPresent()) {
                String address = address(contact.get(), channel);
                return Optional.of(new Ready(delivery, address, address != null && isInvitation(delivery)
                        ? stop.newCode(delivery.donorId()) : null));
            }
            store.cancel(delivery.id());
            if (isInvitation(delivery)) {
                // Without the consent the answer is the consent, whatever the donor chose about the invitations.
                invitations.end(delivery.source(), donor.communications() ? InvitationOutcome.SKIPPED_OPT_OUT
                        : InvitationOutcome.SKIPPED_CONSENT);
            }
        }
    }

    /** Empty when that message may not go to that donor. After the deletion there is one kind that may (ADR-056). */
    private Optional<Contact> contact(Recipient donor, Kind kind) {
        if (donor.erased()) {
            return kind == Kind.CONTACT_BLOOD_BANK ? retained.find(donor.donorId()) : Optional.empty();
        }
        if (kind == Kind.CAMPAIGN_INVITATION && optOuts.optedOut(donor.donorId())) {
            return Optional.empty();
        }
        return !NEEDS_CONSENT.contains(kind) || donor.communications() ? Optional.of(contacts.find(donor.donorId()))
                : Optional.empty();
    }

    private static boolean isInvitation(Delivery delivery) {
        return delivery.message().kind() == Kind.CAMPAIGN_INVITATION;
    }

    private static String address(Contact contact, Channel channel) {
        return channel == Channel.TELEGRAM ? contact.chatId() : contact.email();
    }

    /** Gives it back untouched: the channel has no turn for it now. */
    @Transactional
    void giveBack(Delivery delivery) {
        store.tryAgain(delivery.id(), delivery.attempts(), null, clock.instant());
    }

    @Transactional
    void record(Ready ready, Outcome outcome) {
        Delivery delivery = ready.delivery();
        Instant now = clock.instant();
        int attempts = delivery.attempts() + 1;
        switch (outcome.result()) {
            case SENT -> {
                if (store.sent(delivery.id(), now)) {
                    if (isInvitation(delivery)) {
                        invitations.end(delivery.source(), InvitationOutcome.SENT);
                    } else {
                        events.sent(delivery);
                    }
                }
            }
            case SLOW_DOWN -> store.tryAgain(delivery.id(), delivery.attempts(), outcome.error(),
                    now.plus(outcome.retryAfter() == null ? FIRST_WAIT : outcome.retryAfter()));
            case FAILED -> {
                if (attempts < TRIES.get(delivery.channel())) {
                    store.tryAgain(delivery.id(), attempts, outcome.error(), now.plus(wait(attempts)));
                } else {
                    giveUp(ready, attempts, outcome.error(), now);
                }
            }
            case REFUSED -> giveUp(ready, attempts, outcome.error(), now);
        }
    }

    private void giveUp(Ready ready, int attempts, String error, Instant now) {
        Delivery delivery = ready.delivery();
        // The same order of locks as the rest: first the donor. It also keeps this from crossing with the deletion.
        Recipient donor = recipients.lock(delivery.donorId());
        if (!store.failed(delivery.id(), attempts, error)) {
            return;
        }
        boolean invitation = isInvitation(delivery);
        if (!invitation) {
            events.failed(delivery, error);
        }
        boolean goesOn = delivery.channel() == Channel.TELEGRAM && fallsBackToEmail(ready, donor, error, now);
        if (invitation && !goesOn) {
            invitations.end(delivery.source(), InvitationOutcome.FAILED);
        }
    }

    /** @return whether the email goes on with what Telegram gave up */
    private boolean fallsBackToEmail(Ready ready, Recipient donor, String error, Instant now) {
        Delivery delivery = ready.delivery();
        Contact contact = contact(donor, delivery.message().kind()).orElse(Contact.none(delivery.donorId()));
        if (!donor.erased() && Outcome.BLOCKED.equals(error) && ready.address().equals(contact.chatId())) {
            contacts.save(contact.unlink());
        }
        if (contact.email() != null) {
            store.add(delivery.source(), delivery.notificationId(), delivery.donorId(), delivery.message().kind(),
                    Channel.EMAIL, delivery.expiresAt(), now);
        }
        return contact.email() != null;
    }

    /** 30 s, 2 min, 8 min, 32 min; with jitter, so that what failed together does not come back together. */
    private static Duration wait(int attempts) {
        double factor = Math.pow(WAIT_FACTOR, attempts - 1.0)
                * ThreadLocalRandom.current().nextDouble(1 - JITTER, 1 + JITTER);
        return Duration.ofMillis(Math.round(FIRST_WAIT.toMillis() * factor));
    }
}

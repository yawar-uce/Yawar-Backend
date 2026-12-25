package ec.yawar.notifications.application.message;

import ec.yawar.notifications.application.delivery.Deliveries;
import ec.yawar.notifications.application.inbox.InboxChange;
import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.StockAlert;
import ec.yawar.notifications.domain.message.Texts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Writes the messages, in the transaction of the event that causes them. */
@Service
public class Messages {

    /** The stocks of a bank that fall together, for example when a thermal excursion blocks its units, are one message. */
    static final Duration BURST = Duration.ofMinutes(15);
    private static final List<Audience> STOCK_STAFF = List.of(Audience.role("logistics"),
            Audience.role("administrator"));

    private final MessageStore messages;
    private final RecipientStore recipients;
    private final Deliveries deliveries;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    Messages(MessageStore messages, RecipientStore recipients, Deliveries deliveries,
            ApplicationEventPublisher events, Clock clock) {
        this.messages = messages;
        this.recipients = recipients;
        this.deliveries = deliveries;
        this.events = events;
        this.clock = clock;
    }

    /** @return whether it also leaves the app */
    @Transactional
    public boolean toDonor(String source, UUID donorId, Message message) {
        return toDonor(source, donorId, message, null);
    }

    /**
     * The lock of the donor keeps this from crossing with the deletion of the account.
     *
     * @param expiresAt it does not leave the app from then on; null when it is always of use
     * @return whether it also leaves the app: false when it is only in the inbox, or was written before
     */
    @Transactional
    public boolean toDonor(String source, UUID donorId, Message message, Instant expiresAt) {
        if (recipients.lock(donorId).erased()) {
            return false;
        }
        return add(source, List.of(Audience.donor(donorId)), message, clock.instant())
                .map(id -> deliveries.add(source, id, donorId, message.kind(), expiresAt)).orElse(false);
    }

    /** To who deleted the account (ADR-056): there is no inbox to show it in, it only goes out. */
    @Transactional
    public void toFormerDonor(String source, UUID donorId, Message message) {
        recipients.lock(donorId);
        add(source, List.of(), message, clock.instant())
                .ifPresent(id -> deliveries.add(source, id, donorId, message.kind(), null));
    }

    @Transactional
    public void toStaff(String source, List<Audience> audiences, Message message) {
        add(source, audiences, message, clock.instant());
    }

    private Optional<UUID> add(String source, List<Audience> audiences, Message message, Instant now) {
        Optional<UUID> added = messages.add(source, audiences, message, now);
        added.ifPresent(id -> events.publishEvent(InboxChange.message(id, audiences)));
        return added;
    }

    @Transactional
    public void stockIsCritical(String eventId, UUID bankId, StockAlert alert) {
        Instant now = clock.instant();
        Optional<UUID> open = messages.openStockMessage(bankId, now.minus(BURST));
        if (open.isPresent()) {
            messages.rewrite(open.get(), Texts.stockCritical(messages.addStock(open.get(), alert)));
            events.publishEvent(InboxChange.message(open.get(), STOCK_STAFF));
        } else {
            add("stock:" + bankId + ":" + eventId, STOCK_STAFF, Texts.stockCritical(List.of(alert)), now)
                    .ifPresent(id -> messages.addStock(id, alert));
        }
    }
}

package ec.yawar.notifications.application.message;

import ec.yawar.notifications.application.recipient.DonorData;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.StockAlert;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port to the messages of the app. */
public interface MessageStore extends DonorData {

    /** @return the id of the new message, or empty when that source already has one */
    Optional<UUID> add(String source, List<Audience> audiences, Message message, Instant now);

    /** The message about that bank created after {@code since}. The bank stays locked until the transaction ends. */
    Optional<UUID> openStockMessage(UUID bankId, Instant since);

    /** Adds the stock to the message, or replaces what it said about it. @return everything it speaks of now */
    List<StockAlert> addStock(UUID message, StockAlert alert);

    /** Whether we told that donor of a donation of theirs. */
    boolean hasDonated(UUID donorId);

    /** Changes the text, and nobody has read it any more. */
    void rewrite(UUID message, Message text);
}

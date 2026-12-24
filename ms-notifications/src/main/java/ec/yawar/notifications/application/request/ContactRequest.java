package ec.yawar.notifications.application.request;

import java.time.Instant;
import java.util.UUID;

/** A request to a donor to contact the blood bank. It never says why. */
public record ContactRequest(UUID id, UUID donorId, String requestedBy, Instant requestedAt, Status status) {

    /** IN_APP_ONLY: there was no address, so the message is only in the inbox. */
    public enum Status {
        PENDING, SENT, FAILED, IN_APP_ONLY
    }

    /** What the message and its deliveries come from. */
    static String source(UUID id) {
        return "contact-request:" + id;
    }
}

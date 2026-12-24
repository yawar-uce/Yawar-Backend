package ec.yawar.notifications.domain.message;

import java.time.LocalDate;
import java.util.List;

/** Red: not written yet. */
public final class Texts {

    private static final Message NONE = new Message(null, "", "", "");

    private Texts() {
    }

    public static Message booked(Visit visit) {
        return NONE;
    }

    public static Message rescheduled(Visit visit) {
        return NONE;
    }

    public static Message reminder(Visit visit) {
        return NONE;
    }

    public static Message pointClosed(LocalDate date) {
        return NONE;
    }

    public static Message donationThanks(LocalDate date) {
        return NONE;
    }

    public static Message canDonateAgain() {
        return NONE;
    }

    public static Message request(Kind step, Order order) {
        return NONE;
    }

    public static Message stockCritical(List<StockAlert> alerts) {
        return NONE;
    }
}

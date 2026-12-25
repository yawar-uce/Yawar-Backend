package ec.yawar.notifications.domain.message;

/** What a message is about, as the contract names it. */
public enum Kind {
    APPOINTMENT_BOOKED, APPOINTMENT_RESCHEDULED, APPOINTMENT_REMINDER, APPOINTMENT_CANCELLED, DONATION_THANKS,
    CAN_DONATE_AGAIN, CONTACT_BLOOD_BANK, CAMPAIGN_INVITATION, STOCK_CRITICAL, REQUEST_RESERVED, REQUEST_DISPATCHED,
    REQUEST_DELIVERED, REQUEST_REJECTED, REQUEST_CANCELLED, REQUEST_FAILED;

    /** Thousands are queued at once and none is urgent: these go out when nothing else waits. */
    public boolean goesLast() {
        return this == CAMPAIGN_INVITATION;
    }
}

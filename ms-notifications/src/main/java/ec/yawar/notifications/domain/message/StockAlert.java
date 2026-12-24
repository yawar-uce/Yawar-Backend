package ec.yawar.notifications.domain.message;

/** A stock below its minimum. Type and component are the codes of ms-inventory. */
public record StockAlert(String bloodType, String component, int available, int minimum) {
}

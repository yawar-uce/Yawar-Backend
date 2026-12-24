package ec.yawar.notifications.application.telegram;

/** Port to the count of wrong codes of each chat. */
public interface LinkAttempts {

    boolean tooMany(String chatId);

    void failed(String chatId);
}

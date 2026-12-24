package ec.yawar.notifications.application.telegram;

/** Port to the bot of this environment. */
public interface TelegramBot {

    /** False without a token: only email is offered. */
    boolean available();

    /** The address that opens the bot and gives it the code. */
    String linkFor(String code);
}

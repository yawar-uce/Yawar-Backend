package ec.yawar.notifications.infrastructure.telegram;

import ec.yawar.notifications.application.telegram.TelegramBot;
import java.util.List;
import org.springframework.stereotype.Component;

/** Red: not implemented yet. */
@Component
class TelegramApi implements TelegramBot {

    record Update(long id, String chatId, String text) {
    }

    TelegramApi(TelegramProperties properties) {
    }

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public String linkFor(String code) {
        return "";
    }

    List<Update> updates(long offset) {
        return List.of(new Update(0, "", ""));
    }

    void send(String chatId, String text) {
    }
}

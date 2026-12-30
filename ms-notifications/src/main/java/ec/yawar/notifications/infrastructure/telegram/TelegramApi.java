package ec.yawar.notifications.infrastructure.telegram;

import ec.yawar.notifications.application.telegram.TelegramBot;
import ec.yawar.notifications.infrastructure.telegram.TelegramException.Kind;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The operations of the Bot API that this service uses. The client is built here and not taken from Spring Boot on
 * purpose: that one records the address of each call in the traces, and here the address holds the token.
 */
@Component
class TelegramApi implements TelegramBot {

    /**
     * A text written to the bot in a private chat, or a button pressed there.
     *
     * @param press null when it is not a button
     */
    record Update(long id, String chatId, String text, Press press) {
    }

    /** A button under a message of the bot that somebody pressed. */
    record Press(String id, String data) {
    }

    private static final Duration CONNECT = Duration.ofSeconds(2);
    private static final Duration MARGIN = Duration.ofSeconds(5);

    private final TelegramProperties properties;
    private final RestClient client;
    private final JsonMapper json = JsonMapper.builder().build();

    TelegramApi(TelegramProperties properties) {
        this.properties = properties;
        JdkClientHttpRequestFactory http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT).build());
        http.setReadTimeout(properties.pollTimeout().plus(MARGIN));
        this.client = RestClient.builder().requestFactory(http).build();
    }

    @Override
    public boolean available() {
        return properties.configured();
    }

    @Override
    public String linkFor(String code) {
        return "https://t.me/" + properties.botName() + "?start=" + code;
    }

    /** The messages from {@code offset} on; asking for an offset makes Telegram forget the ones before it. */
    List<Update> updates(long offset) {
        JsonNode result = call("getUpdates", Map.of("offset", offset, "timeout", properties.pollTimeout().toSeconds(),
                "allowed_updates", List.of("message", "callback_query")));
        return result.valueStream().map(u -> {
            JsonNode pressed = u.path("callback_query");
            JsonNode message = pressed.isObject() ? pressed.path("message") : u.path("message");
            boolean mine = "private".equals(message.at("/chat/type").asString(""));
            return new Update(u.path("update_id").asLong(), message.at("/chat/id").asString(""),
                    mine && !pressed.isObject() ? message.path("text").asString("") : "",
                    mine && pressed.isObject() ? new Press(pressed.path("id").asString(""),
                            pressed.path("data").asString("")) : null);
        }).toList();
    }

    /** Tells Telegram that the press was heard: until then the button shows that it waits. */
    void answer(String pressId) {
        call("answerCallbackQuery", Map.of("callback_query_id", pressId));
    }

    /** @param data what comes back when the button is pressed; Telegram takes up to 64 bytes */
    void send(String chatId, String text, String button, String data) {
        call("sendMessage", Map.of("chat_id", chatId, "text", text, "reply_markup",
                Map.of("inline_keyboard", List.of(List.of(Map.of("text", button, "callback_data", data))))));
    }

    void send(String chatId, String text) {
        call("sendMessage", Map.of("chat_id", chatId, "text", text));
    }

    private JsonNode call(String method, Map<String, Object> body) {
        try {
            String answer = client.post().uri(properties.apiUrl() + "/bot{token}/" + method, properties.botToken())
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body)).retrieve()
                    .body(String.class);
            return json.readTree(answer == null ? "{}" : answer).path("result");
        } catch (RestClientResponseException e) {
            throw refused(e.getStatusCode().value(), e.getResponseBodyAsString());
        } catch (RestClientException | JacksonException e) {
            throw new TelegramException(Kind.UNAVAILABLE, null);
        }
    }

    private TelegramException refused(int status, String body) {
        return switch (status) {
            case 429 -> new TelegramException(Kind.RATE_LIMITED, retryAfter(body));
            case 403 -> new TelegramException(Kind.BLOCKED, null);
            case 400 -> new TelegramException(Kind.REJECTED, null);
            default -> new TelegramException(Kind.UNAVAILABLE, null);
        };
    }

    private Duration retryAfter(String body) {
        try {
            long seconds = json.readTree(body).at("/parameters/retry_after").asLong(0);
            return seconds > 0 ? Duration.ofSeconds(seconds) : null;
        } catch (JacksonException e) {
            return null;
        }
    }
}

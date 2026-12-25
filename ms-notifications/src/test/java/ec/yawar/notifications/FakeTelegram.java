package ec.yawar.notifications;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Bot API of Telegram as far as this service uses it. The tests never talk to the real one. */
public final class FakeTelegram {

    public static final String TOKEN = "123456:TEST-TOKEN-OF-NO-BOT";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A message the bot sent. */
    public record Sent(String chat, String text) {
    }

    /** A button under a message the bot sent. */
    public record Button(String chat, String text, String data) {
    }

    private record Update(long id, String json) {
    }

    private record Answer(int status, String body) {
    }

    private final HttpServer server;
    private final List<Update> updates = new ArrayList<>();
    private final List<Sent> sent = new ArrayList<>();
    private final List<Button> buttons = new ArrayList<>();
    private final List<String> answeredPresses = new ArrayList<>();
    private List<String> allowedUpdates = List.of();
    private final Deque<Answer> nextSends = new ArrayDeque<>();
    private final Map<String, Answer> refusals = new HashMap<>();
    private final AtomicLong ids = new AtomicLong(1000);
    private int polls;
    private int failingPolls;
    private volatile Duration slowness = Duration.ZERO;
    private int burst = -1;
    private int leftOfTheBurst;
    private long waitAfterTheBurst;

    public FakeTelegram() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Somebody writes to the bot in a private chat. */
    public synchronized void write(String chat, String text) {
        write(chat, "private", text);
    }

    public synchronized void write(String chat, String type, String text) {
        long id = ids.incrementAndGet();
        updates.add(new Update(id, "{\"update_id\":%d,\"message\":{\"message_id\":1,\"chat\":{\"id\":%s,\"type\":\"%s\"},"
                .formatted(id, chat, type) + "\"text\":" + JSON.writeValueAsString(text) + "}}"));
    }

    /** Somebody presses a button under a message of the bot, in a private chat. */
    public synchronized String press(String chat, String data) {
        return press(chat, "private", data);
    }

    /** @return the id of the press, which the bot has to answer */
    public synchronized String press(String chat, String type, String data) {
        long id = ids.incrementAndGet();
        String press = "press-" + id;
        updates.add(new Update(id, ("{\"update_id\":%d,\"callback_query\":{\"id\":\"%s\",\"from\":{\"id\":%s},"
                + "\"message\":{\"message_id\":1,\"chat\":{\"id\":%s,\"type\":\"%s\"}},").formatted(id, press, chat, chat,
                type) + "\"data\":" + JSON.writeValueAsString(data) + "}}"));
        return press;
    }

    public synchronized List<Button> buttonsTo(String chat) {
        return buttons.stream().filter(b -> b.chat.equals(chat)).toList();
    }

    /** The presses the bot answered, so that the button stops waiting. */
    public synchronized List<String> answeredPresses() {
        return List.copyOf(answeredPresses);
    }

    /** The kinds of update the bot asked for the last time: Telegram gives no other. */
    public synchronized List<String> allowedUpdates() {
        return allowedUpdates;
    }

    /** Everything the bot sent, the oldest first. */
    public synchronized List<Sent> sent() {
        return List.copyOf(sent);
    }

    /**
     * Like the real one under load: it takes that many messages and answers 429 to the rest, with that wait, until
     * {@link #refill()}. The test says when the wait is over: this Telegram has no clock.
     */
    public synchronized void limitSends(int messages, Duration wait) {
        burst = messages;
        leftOfTheBurst = messages;
        waitAfterTheBurst = wait.toSeconds();
    }

    public synchronized void refill() {
        leftOfTheBurst = burst;
    }

    public synchronized void noLimit() {
        burst = -1;
    }

    public synchronized List<Sent> sentTo(String chat) {
        return sent.stream().filter(s -> s.chat.equals(chat)).toList();
    }

    /** The next message is answered like this instead of being sent. */
    public synchronized void answerNext(int status, String body) {
        nextSends.add(new Answer(status, body));
    }

    /** Every message to that chat is answered like this. */
    public synchronized void answerTo(String chat, int status, String body) {
        refusals.put(chat, new Answer(status, body));
    }

    public synchronized void failPolls(int times) {
        failingPolls = times;
    }

    public synchronized int failingPollsLeft() {
        return failingPolls;
    }

    public synchronized int polls() {
        return polls;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
        Answer answer;
        if (path.equals("/bot" + TOKEN + "/getUpdates")) {
            answer = updates(body.path("offset").asLong(0), body.path("allowed_updates").valueStream()
                    .map(JsonNode::asString).toList());
        } else if (path.equals("/bot" + TOKEN + "/sendMessage")) {
            answer = send(body);
        } else if (path.equals("/bot" + TOKEN + "/answerCallbackQuery")) {
            answer = answered(body.path("callback_query_id").asString());
        } else {
            answer = new Answer(404, "{\"ok\":false,\"error_code\":404,\"description\":\"Not Found\"}");
        }
        byte[] bytes = answer.body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** Like the real one: an offset confirms, and forgets, everything before it. */
    private Answer updates(long offset, List<String> allowed) {
        synchronized (this) {
            polls++;
            allowedUpdates = allowed;
            if (failingPolls > 0) {
                failingPolls--;
                return new Answer(502, "Bad Gateway");
            }
            updates.removeIf(u -> u.id < offset);
            // Like the real one: a kind that was not asked for is never given.
            List<String> given = updates.stream().map(Update::json)
                    .filter(json -> allowed.contains(json.contains("\"callback_query\"") ? "callback_query" : "message"))
                    .toList();
            if (!given.isEmpty()) {
                return new Answer(200, "{\"ok\":true,\"result\":[" + String.join(",", given) + "]}");
            }
        }
        try {
            Thread.sleep(50);   // a very short long poll, so that the poller does not spin
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new Answer(200, "{\"ok\":true,\"result\":[]}");
    }

    private synchronized Answer answered(String press) {
        answeredPresses.add(press);
        return new Answer(200, "{\"ok\":true,\"result\":true}");
    }

    /** From now on every message takes that long. */
    public void beSlow(Duration delay) {
        slowness = delay;
    }

    private Answer send(JsonNode body) {
        try {
            Thread.sleep(slowness);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return record(body);
    }

    private synchronized Answer record(JsonNode body) {
        if (!nextSends.isEmpty()) {
            return nextSends.poll();
        }
        Answer refusal = refusals.get(body.path("chat_id").asString());
        if (refusal != null) {
            return refusal;
        }
        if (burst >= 0 && leftOfTheBurst-- <= 0) {
            return new Answer(429, "{\"ok\":false,\"error_code\":429,\"parameters\":{\"retry_after\":"
                    + waitAfterTheBurst + "}}");
        }
        sent.add(new Sent(body.path("chat_id").asString(), body.path("text").asString()));
        body.at("/reply_markup/inline_keyboard").valueStream().flatMap(JsonNode::valueStream)
                .forEach(b -> buttons.add(new Button(body.path("chat_id").asString(), b.path("text").asString(),
                        b.path("callback_data").asString())));
        return new Answer(200, "{\"ok\":true,\"result\":{\"message_id\":7}}");
    }
}

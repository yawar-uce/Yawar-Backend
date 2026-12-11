package ec.yawar.e2e;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Listens to the events of the cold chain on RabbitMQ through the management API, with a queue of its own: no AMQP
 * client is needed and nothing the stack runs is touched. The queue is bound to {@code yawar.events} before the test
 * publishes anything (the relay publishes whether or not a queue is bound, and an unbound event is lost), expires by
 * itself after ten minutes if the test dies, and is deleted by {@link #close()}. Messages are fetched with
 * {@code ack_requeue_false}, so they are consumed here and never seen twice; every fetched one is kept in order.
 *
 * <p>It also tells whether n8n is there: the queue {@code n8n.coldchain-alerts} exists and has a consumer.
 */
final class RabbitTap implements AutoCloseable {

    private static final String EXCHANGE = "yawar.events";
    static final String N8N_QUEUE = "n8n.coldchain-alerts";
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A message of the tap: its routing key and the Yawar envelope. */
    record Event(String routingKey, Map<String, Object> envelope) {
        @SuppressWarnings("unchecked")
        Map<String, Object> payload() {
            return (Map<String, Object>) envelope.get("payload");
        }

        String fridgeId() {
            return (String) payload().get("fridgeId");
        }
    }

    private final ColdChainConfig config;
    private final String queue = "e2e-coldchain-" + UUID.randomUUID().toString().substring(0, 12);
    private final List<Event> seen = new ArrayList<>();
    private boolean open;

    RabbitTap(ColdChainConfig config) {
        this.config = config;
    }

    private RequestSpecification api() {
        return given().baseUri(config.rabbitUrl()).auth().preemptive().basic(config.rabbitUser(), config.rabbitPassword())
                .contentType(ContentType.JSON);
    }

    private String vhost() {
        return URLEncoder.encode(config.rabbitVhost(), StandardCharsets.UTF_8);
    }

    /**
     * Declares the queue and binds it to the three excursion routing keys. Call it inside the try of the
     * try-with-resources, after the constructor: {@code try (RabbitTap tap = new RabbitTap(config)) { tap.open(); ... }},
     * so that when a binding fails, {@link #close()} still deletes the queue that was already declared.
     */
    RabbitTap open() {
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("durable", true);   // a transient non-exclusive queue is a deprecated feature of RabbitMQ 4
        declaration.put("auto_delete", false);
        declaration.put("arguments", Map.of("x-expires", 600_000, "x-queue-type", "classic"));
        open = true;   // before the call: a declaration that failed half way may still have created the queue
        expect(api().body(declaration).put("/api/queues/" + vhost() + "/" + queue), 201, 204);
        for (String key : List.of("coldchain.excursion.started", "coldchain.excursion.detected",
                "coldchain.excursion.closed")) {
            expect(api().body(Map.of("routing_key", key))
                    .post("/api/bindings/" + vhost() + "/e/" + EXCHANGE + "/q/" + queue), 201);
        }
        return this;
    }

    /** Fetches what arrived since the last call and returns every event seen so far (oldest first). */
    @SuppressWarnings("unchecked")
    synchronized List<Event> events() {
        Response res = api().body(Map.of("count", 100, "ackmode", "ack_requeue_false", "encoding", "auto"))
                .post("/api/queues/" + vhost() + "/" + queue + "/get");
        expect(res, 200);
        for (Map<String, Object> message : res.jsonPath().<Map<String, Object>>getList("$")) {
            try {
                seen.add(new Event((String) message.get("routing_key"),
                        JSON.readValue((String) message.get("payload"), Map.class)));
            } catch (java.io.IOException e) {
                throw new IllegalStateException("A message of " + queue + " is not a JSON envelope", e);
            }
        }
        return List.copyOf(seen);
    }

    /** The events of one fridge with that routing key. */
    List<Event> of(String fridgeId, String routingKey) {
        return events().stream().filter(e -> e.routingKey().equals(routingKey) && fridgeId.equals(e.fridgeId())).toList();
    }

    /** True when n8n consumes its alert queue: the mail leg of the alert can then be asserted in Mailpit. */
    boolean n8nIsConsuming() {
        Response res = api().get("/api/queues/" + vhost() + "/" + N8N_QUEUE);
        return res.statusCode() == 200 && res.jsonPath().getInt("consumers") >= 1;
    }

    @Override
    public void close() {
        if (!open) {
            return;
        }
        open = false;
        try {
            api().delete("/api/queues/" + vhost() + "/" + queue);
        } catch (RuntimeException e) {
            System.err.println("E2E CLEANUP: queue " + queue + " could not be deleted; it expires by itself in 10 minutes");
        }
    }

    private static void expect(Response res, int... statuses) {
        for (int status : statuses) {
            if (res.statusCode() == status) {
                return;
            }
        }
        throw new IllegalStateException("RabbitMQ management API answered " + res.statusCode() + " for "
                + res.getStatusLine() + ": check RABBITMQ_USER/RABBITMQ_PASSWORD and the vhost");
    }
}

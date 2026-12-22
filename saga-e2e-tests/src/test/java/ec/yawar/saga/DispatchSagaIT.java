package ec.yawar.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dispatch saga from end to end: a hospital and logistics talk REST to ms-distribution, which talks only through
 * RabbitMQ to ms-inventory. What happened to the units is read in the database of ms-inventory. Every test uses its own
 * blood type, so they share the stack and never each other's units.
 */
class DispatchSagaIT {

    private static final Duration PATIENCE = Duration.ofSeconds(Long.getLong("saga.patience", 60));
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String HOSPITAL = SagaStack.token("hospital", "quito-hcam");
    private static final String LOGISTICS = SagaStack.token("logistics", null);

    record Answer(int status, JsonNode body) {
    }

    // --- scenarios -----------------------------------------------------------------------------------------------

    @Test
    void happyPath_theUnitsReachTheHospital() throws Exception {
        List<UUID> units = stock("O_NEG", 3);

        UUID request = create("O_NEG", 2);
        JsonNode reserved = awaitStatus(request, "RESERVED");
        assertThat(reserved.path("units").size()).isEqualTo(2);
        assertThat(statuses(units)).containsExactlyInAnyOrder("RESERVED", "RESERVED", "AVAILABLE");

        assertThat(act(LOGISTICS, request, "dispatch", reserved).status()).isEqualTo(202);
        JsonNode dispatched = awaitStatus(request, "DISPATCHED");
        assertThat(statuses(units)).containsExactlyInAnyOrder("IN_TRANSIT", "IN_TRANSIT", "AVAILABLE");

        assertThat(act(LOGISTICS, request, "deliver", dispatched).status()).isEqualTo(202);
        awaitStatus(request, "DELIVERED");
        assertThat(statuses(units)).containsExactlyInAnyOrder("DELIVERED", "DELIVERED", "AVAILABLE");
        assertThat(timeline(request)).containsExactly("PENDING", "RESERVED", "DISPATCHED", "DELIVERED");
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(column("distribution_db",
                "SELECT event_type FROM outbox WHERE aggregate_id = '" + request + "' AND published_at IS NOT NULL "
                        + "ORDER BY aggregate_version")).containsExactly("distribution.request.created",
                "distribution.request.reserved", "distribution.request.dispatched", "distribution.request.delivered"));
    }

    @Test
    void withoutEnoughStock_theRequestIsRejectedAndNothingIsHeld() throws Exception {
        List<UUID> units = stock("O_POS", 1);

        UUID request = create("O_POS", 2);

        assertThat(awaitStatus(request, "REJECTED").path("statusReason").asString()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(statuses(units)).containsExactly("AVAILABLE");
    }

    @Test
    void cancelling_returnsTheUnitsToTheStock() throws Exception {
        List<UUID> units = stock("A_NEG", 2);
        UUID request = create("A_NEG", 2);
        JsonNode reserved = awaitStatus(request, "RESERVED");
        assertThat(statuses(units)).containsOnly("RESERVED");

        Answer cancelled = act(HOSPITAL, request, "cancel", reserved);

        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.body().path("status").asString()).isEqualTo("CANCELLED");
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(statuses(units)).containsOnly("AVAILABLE"));
        assertThat(get(request).path("status").asString()).isEqualTo("CANCELLED");
    }

    @Test
    void aBlockedUnit_isReplacedByAnotherOne() throws Exception {
        List<UUID> units = stock("B_NEG", 2);
        UUID request = create("B_NEG", 1);
        JsonNode reserved = awaitStatus(request, "RESERVED");
        String blocked = reserved.path("units").path(0).path("unitId").asString();

        block(blocked);

        await().atMost(PATIENCE).untilAsserted(() -> {
            JsonNode now = get(request);
            assertThat(now.path("status").asString()).isEqualTo("RESERVED");
            assertThat(now.path("units").path(0).path("unitId").asString()).isNotEqualTo(blocked);
        });
        assertThat(statuses(units)).containsExactlyInAnyOrder("QUARANTINE", "RESERVED");
        assertThat(timeline(request)).containsExactly("PENDING", "RESERVED", "PENDING", "RESERVED");
        assertThat(get(request).path("attempts").asInt()).isEqualTo(2);
    }

    @Test
    void aRequestNobodyAttends_isGivenUpAndItsUnitsAreFreeAgain() throws Exception {
        List<UUID> units = stock("B_POS", 2);
        UUID request = create("B_POS", 2);
        List<String> expired = new ArrayList<>();
        for (int expiry = 1; expiry <= 4; expiry++) {   // DISTRIBUTION_MAX_EXPIRIES
            String reservation = await().atMost(PATIENCE).pollInterval(Duration.ofMillis(200)).until(() -> get(request),
                    seen -> "RESERVED".equals(seen.path("status").asString())
                            && !expired.contains(seen.path("reservationId").asString()))
                    .path("reservationId").asString();
            expired.add(reservation);
            endNow(reservation);
        }

        assertThat(awaitStatus(request, "FAILED").path("statusReason").asString()).isEqualTo("RESERVATION_ABANDONED");
        assertThat(statuses(units)).containsOnly("AVAILABLE");
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(column("distribution_db",
                "SELECT event_type FROM outbox WHERE published_at IS NOT NULL AND (aggregate_id = '" + request
                        + "' AND event_type = 'distribution.request.failed' OR event_type = 'inventory.release' "
                        + "AND aggregate_id = '" + UUID.fromString(expired.getLast()) + "')"))
                .containsExactlyInAnyOrder("distribution.request.failed", "inventory.release"));
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5))
                .until(() -> "FAILED".equals(get(request).path("status").asString())
                        && List.of("AVAILABLE", "AVAILABLE").equals(statuses(units)));
    }

    @Test
    void whenInventoryDoesNotAnswer_theRequestTimesOutAndNoUnitStaysHeld() throws Exception {
        List<UUID> units = stock("AB_NEG", 1);
        DockerClient docker = DockerClientFactory.instance().client();
        UUID request;

        docker.pauseContainerCmd(SagaStack.INVENTORY.getContainerId()).exec();
        try {
            request = create("AB_NEG", 1);
            JsonNode rejected = awaitStatus(request, "REJECTED");
            assertThat(rejected.path("statusReason").asString()).isEqualTo("SAGA_TIMEOUT");
        } finally {
            docker.unpauseContainerCmd(SagaStack.INVENTORY.getContainerId()).exec();
        }

        // ms-inventory wakes up and finds both commands waiting: it reserves and, right after, releases.
        String reservation = get(request).path("reservationId").asString();
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(column("inventory_db",
                "SELECT status FROM reservation WHERE id = '" + UUID.fromString(reservation) + "'"))
                .containsExactly("RELEASED"));
        assertThat(statuses(units)).containsExactly("AVAILABLE");
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5))
                .until(() -> "REJECTED".equals(get(request).path("status").asString()));
    }

    @Test
    void anotherHospital_cannotSeeNorCancelTheRequest() throws Exception {
        UUID request = create("AB_POS", 1);
        JsonNode rejected = awaitStatus(request, "REJECTED");
        String other = SagaStack.token("hospital", "guayaquil-htmc");

        assertThat(call(SagaStack.DISTRIBUTION, "GET", "/api/v1/requests/" + request, other, null).status())
                .isEqualTo(404);
        assertThat(act(other, request, "cancel", rejected).status()).isEqualTo(404);
    }

    // --- ms-distribution over REST --------------------------------------------------------------------------------

    private static UUID create(String bloodType, int quantity) throws Exception {
        Answer answer = call(SagaStack.DISTRIBUTION, "POST", "/api/v1/requests", HOSPITAL,
                "{\"bloodType\":\"" + bloodType + "\",\"component\":\"RBC\",\"quantity\":" + quantity
                        + ",\"priority\":\"URGENT\"}", "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(answer.status()).isEqualTo(202);
        return UUID.fromString(answer.body().path("id").asString());
    }

    private static JsonNode get(UUID request) throws Exception {
        return call(SagaStack.DISTRIBUTION, "GET", "/api/v1/requests/" + request, HOSPITAL, null).body();
    }

    private static Answer act(String token, UUID request, String action, JsonNode seen) throws Exception {
        return call(SagaStack.DISTRIBUTION, "POST", "/api/v1/requests/" + request + "/" + action, token, "",
                "If-Match", "\"" + seen.path("version").asLong() + "\"");
    }

    private static JsonNode awaitStatus(UUID request, String status) {
        return await().atMost(PATIENCE).pollInterval(Duration.ofMillis(200))
                .until(() -> get(request), seen -> status.equals(seen.path("status").asString()));
    }

    private static List<String> timeline(UUID request) throws Exception {
        List<String> statuses = new ArrayList<>();
        call(SagaStack.DISTRIBUTION, "GET", "/api/v1/requests/" + request + "/history", LOGISTICS, null).body()
                .path("items").forEach(change -> statuses.add(change.path("to").asString()));
        return statuses;
    }

    // --- ms-inventory ---------------------------------------------------------------------------------------------

    /** Units ready to be reserved, as if they had been released from quarantine. */
    private static List<UUID> stock(String bloodType, int count) throws SQLException {
        List<UUID> units = new ArrayList<>();
        try (Connection connection = database("inventory_db");
                PreparedStatement insert = connection.prepareStatement("INSERT INTO blood_unit (id, donation_id, "
                        + "donor_id, blood_type, component, collected_at, expires_at, status, bank_id) VALUES (?, "
                        + "gen_random_uuid(), gen_random_uuid(), ?, 'RBC', now() - interval '1 day', "
                        + "now() + interval '20 days', 'AVAILABLE', gen_random_uuid())")) {
            for (int i = 0; i < count; i++) {
                UUID unit = UUID.randomUUID();
                insert.setObject(1, unit);
                insert.setString(2, bloodType);
                insert.executeUpdate();
                units.add(unit);
            }
        }
        return units;
    }

    /** The 30 minutes of a reservation are over: the sweep of ms-inventory does the rest. */
    private static void endNow(String reservation) throws SQLException {
        try (Connection connection = database("inventory_db");
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE reservation SET expires_at = now() - interval '1 second' WHERE id = ?")) {
            update.setObject(1, UUID.fromString(reservation));
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    private static List<String> statuses(List<UUID> units) throws SQLException {
        return column("inventory_db", "SELECT status FROM blood_unit WHERE id IN ('"
                + String.join("','", units.stream().map(UUID::toString).toList()) + "')");
    }

    /** Logistics puts the unit in quarantine, over the API of ms-inventory. */
    private static void block(String unit) throws Exception {
        long version = call(SagaStack.INVENTORY, "GET", "/api/v1/units/" + unit, LOGISTICS, null).body()
                .path("version").asLong();
        assertThat(call(SagaStack.INVENTORY, "PATCH", "/api/v1/units/" + unit + "/state", LOGISTICS,
                "{\"status\":\"QUARANTINE\"}", "If-Match", "\"" + version + "\"").status()).isEqualTo(200);
    }

    // --- plumbing -------------------------------------------------------------------------------------------------

    private static Answer call(GenericContainer<?> service, String method, String path, String token, String body,
            String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(SagaStack.url(service) + path))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(),
                response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body()));
    }

    private static Connection database(String name) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://" + SagaStack.POSTGRES.getHost() + ":"
                + SagaStack.POSTGRES.getMappedPort(5432) + "/" + name, SagaStack.POSTGRES.getUsername(),
                SagaStack.POSTGRES.getPassword());
    }

    private static List<String> column(String database, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Connection connection = database(database);
                ResultSet rows = connection.createStatement().executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }
}

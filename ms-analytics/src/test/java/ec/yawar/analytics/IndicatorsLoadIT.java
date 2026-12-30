package ec.yawar.analytics;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.delivered;
import static ec.yawar.analytics.History.donation;
import static ec.yawar.analytics.History.expired;
import static ec.yawar.analytics.History.requestCreated;
import static ec.yawar.analytics.History.requestDelivered;
import static ec.yawar.analytics.History.reserved;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.History.Event;
import ec.yawar.analytics.infrastructure.config.IndicatorsProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * RNF-05 for the indicators: with 100 people reading at once, 95 of every 100 answers arrive within 2 seconds.
 *
 * <p>The people are 100 threads that call the real HTTP port of the service (Tomcat, the security filter chain, the
 * controllers, the ClickHouse adapter), over a history of 30 000 units and their events in real ClickHouse with the
 * memory of the local stack (1 GiB). Each one asks 20 times in a row, as a dashboard that refreshes: most ask for the
 * default dashboard, some for one of five points, some for the expiry risk. What is NOT here: the API Gateway and
 * Keycloak (the token is accepted by a stand-in decoder); the run through both is load-tests/analytics-load.js.
 */
class IndicatorsLoadIT extends AbstractAnalyticsIT {

    private static final int PEOPLE = 100;
    private static final int TURNS = 20;
    private static final int UNITS = 30_000;
    private static final Duration LIMIT = Duration.ofSeconds(2);
    private static final String[] TYPES = {"O_NEG", "O_POS", "A_NEG", "A_POS", "B_NEG", "B_POS", "AB_NEG", "AB_POS"};
    private static final String[] COMPONENTS = {"RBC", "PLASMA", "PLATELETS"};

    @LocalServerPort int port;
    @Autowired IndicatorsProperties properties;

    @AfterEach
    void rememberNothingAgain() {
        properties.setCacheTtl(Duration.ZERO);
        History.clear(clickHouse);
    }

    private static String point(int n) {
        return "0e3f1d5c-0000-4000-8000-00000000000" + n;
    }

    /** 30 000 units in five points: most available, some reserved, delivered or expired; donations and requests. */
    private void aNetworkOfSomeSize() {
        Instant start = NOW.minus(Duration.ofDays(25));
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < UNITS; i++) {
            String unit = "unit-" + i;
            String bank = point(i % 5);
            String type = TYPES[i % TYPES.length];
            String component = COMPONENTS[i % COMPONENTS.length];
            Instant at = start.plusSeconds(60L * i);
            Instant expires = NOW.plus(Duration.ofDays(1 + i % 40));
            events.add(available(unit, 2, at, bank, type, component, expires));
            switch (i % 10) {
                case 0 -> events.add(reserved("r-" + i, 1, at.plusSeconds(600), type, component, bank, expires, unit));
                case 1 -> {
                    events.add(reserved("r-" + i, 1, at.plusSeconds(600), type, component, bank, expires, unit));
                    events.add(delivered("r-" + i, 3, at.plusSeconds(7200), unit));
                }
                case 2 -> events.add(expired(unit, 3, at.plusSeconds(900), bank, type, component, at.plusSeconds(800)));
                default -> { }
            }
            if (i % 6 == 0) {
                events.add(donation("donation-" + i, at, bank));
            }
            if (i % 15 == 0) {
                events.add(requestCreated("request-" + i, at, type, component, 1 + i % 4));
                events.add(requestDelivered("request-" + i, at.plusSeconds(3600L * (1 + i % 30)), type, component, 1));
            }
        }
        History.write(clickHouse, NOW.minusSeconds(3600), events);
    }

    @Test
    void with100PeopleReadingAtOnce95OfEvery100AnswersArriveWithinTwoSeconds() throws Exception {
        aNetworkOfSomeSize();
        when(jwtDecoder.decode(anyString())).thenAnswer(call -> Jwt.withTokenValue(call.getArgument(0))
                .header("alg", "none").subject("load").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("realm_access", Map.of("roles", List.of("logistics"))).build());
        properties.setCacheTtl(Duration.ofSeconds(5));
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        ConcurrentLinkedQueue<Long> millis = new ConcurrentLinkedQueue<>();
        ConcurrentHashMap<Integer, Integer> statuses = new ConcurrentHashMap<>();

        long started = System.nanoTime();
        try (ExecutorService people = Executors.newFixedThreadPool(PEOPLE)) {
            for (int person = 0; person < PEOPLE; person++) {
                int who = person;
                people.submit(() -> {
                    for (int turn = 0; turn < TURNS; turn++) {
                        long asked = System.nanoTime();
                        int status;
                        try {
                            status = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                                            + path(who, turn))).header("Authorization", "Bearer load-" + who)
                                    .timeout(Duration.ofSeconds(60)).GET().build(),
                                    HttpResponse.BodyHandlers.discarding()).statusCode();
                        } catch (Exception failure) {
                            status = -1;
                        }
                        millis.add((System.nanoTime() - asked) / 1_000_000);
                        statuses.merge(status, 1, Integer::sum);
                    }
                });
            }
        }
        long seconds = Math.max(1, (System.nanoTime() - started) / 1_000_000_000);

        List<Long> sorted = new ArrayList<>(millis);
        Collections.sort(sorted);
        long p50 = sorted.get(sorted.size() / 2);
        long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
        long p99 = sorted.get((int) Math.ceil(sorted.size() * 0.99) - 1);
        System.out.printf("LOAD indicators: %d people x %d turns over %d units: %d answers in %d s (%d/s), statuses %s, "
                        + "p50 %d ms, p95 %d ms, p99 %d ms, max %d ms; %d processors, %d MiB of heap%n",
                PEOPLE, TURNS, UNITS, sorted.size(), seconds, sorted.size() / seconds, statuses, p50, p95, p99,
                sorted.getLast(), Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() / (1024 * 1024));

        assertThat(sorted).hasSize(PEOPLE * TURNS);
        assertThat(statuses).as("every answer is a 200: nothing was shed and nothing failed")
                .containsOnlyKeys(200).containsEntry(200, PEOPLE * TURNS);
        assertThat(p95).as("p95 in milliseconds").isLessThanOrEqualTo(LIMIT.toMillis());
    }

    /** Six of every ten ask for the default dashboard, three for the dashboard of a point, one for the expiry risk. */
    private static String path(int person, int turn) {
        int kind = (person + turn) % 10;
        if (kind < 6) {
            return "/api/v1/analytics/dashboard";
        }
        if (kind < 9) {
            return "/api/v1/analytics/dashboard?pointId=" + point((person + turn) % 5);
        }
        return "/api/v1/analytics/expiry-risk";
    }
}

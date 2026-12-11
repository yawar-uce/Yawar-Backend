package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Shared tools of the YAW-239 acceptance tests: donors with an eligibility row, the four appointment calls, reading
 * the free capacity the way a donor sees it, a runner that starts requests at the same instant, and the invariant that
 * is checked after every test.
 *
 * <p>The eligibility rows are inserted directly into the database, as the event consumer would write them: the consumer
 * that fills this projection from ms-donors is covered by EligibilityConsumerIT, and a direct insert keeps these
 * tests about booking only.
 */
abstract class AbstractBookingAcceptanceIT extends AbstractAppointmentsIT {

    protected static final String APPOINTMENTS = "/api/v1/appointments";

    /**
     * For the tests that start many requests at once: the pool and lock waits of the parallel tests are longer than
     * the production ones (2 s each), so that 30 requests queue on a slow CI runner instead of timing out. What the
     * tests assert does not depend on those limits. Classes with this annotation share one Spring context.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @TestPropertySource(properties = {
            "spring.datasource.hikari.connection-timeout=30000",
            "spring.datasource.hikari.data-source-properties.options=-c statement_timeout=60000 -c lock_timeout=30000"})
    protected @interface PatientDatabase {
    }

    /**
     * The invariant of every booking test: for every slot, {@code booked} equals the number of its appointments that
     * are not cancelled. A leaked or lost place shows up here whatever the test was about.
     */
    @AfterEach
    void bookedMatchesTheAppointmentsOfEverySlot() {
        List<String> broken = jdbc.sql("SELECT s.id || ' booked=' || s.booked || ' appointments=' || count(a.id) "
                        + "FROM slot s LEFT JOIN appointment a ON a.slot_id = s.id "
                        + "AND a.status IN ('BOOKED', 'COMPLETED', 'NO_SHOW') "
                        + "GROUP BY s.id, s.booked HAVING s.booked <> count(a.id)")
                .query(String.class).list();
        assertThat(broken).as("slots whose booked count differs from their non-cancelled appointments").isEmpty();
    }

    // --- donors -----------------------------------------------------------------------------------------------

    protected static JwtRequestPostProcessor token(String userId) {
        return jwt().jwt(j -> j.subject(userId)).authorities(new SimpleGrantedAuthority("ROLE_donor"));
    }

    protected static String key() {
        return UUID.randomUUID().toString();
    }

    protected String eligibleDonor() {
        return donorWith(true, null);
    }

    /** A donor as ms-donors would have announced it; returns the Keycloak subject that the token carries. */
    protected String donorWith(boolean eligible, LocalDate nextEligibleDate) {
        String userId = UUID.randomUUID().toString();
        insertEligibility(userId, eligible, nextEligibleDate);
        return userId;
    }

    protected void insertEligibility(String userId, boolean eligible, LocalDate nextEligibleDate) {
        jdbc.sql("INSERT INTO eligibility (donor_id, user_id, eligible, next_date, profile_complete, "
                        + "aggregate_version) VALUES (?, ?, ?, ?, true, 1)")
                .params(UUID.randomUUID(), userId, eligible, nextEligibleDate).update();
    }

    // --- calls ------------------------------------------------------------------------------------------------

    protected ResultActions book(String userId, UUID slotId, String key) throws Exception {
        return mvc.perform(post(APPOINTMENTS).with(token(userId)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("slotId", slotId))));
    }

    protected ResultActions reschedule(String userId, UUID id, UUID slotId, String ifMatch) throws Exception {
        MockHttpServletRequestBuilder request = put(APPOINTMENTS + "/" + id).with(token(userId))
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("slotId", slotId)));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    protected ResultActions cancel(String userId, UUID id) throws Exception {
        return mvc.perform(delete(APPOINTMENTS + "/" + id).with(token(userId)));
    }

    protected ResultActions getOne(String userId, UUID id) throws Exception {
        return mvc.perform(get(APPOINTMENTS + "/" + id).with(token(userId)));
    }

    protected ResultActions mine(String userId) throws Exception {
        return mvc.perform(get(APPOINTMENTS + "/me").with(token(userId)));
    }

    protected JsonNode mineItems(String userId) throws Exception {
        return JSON.readTree(mine(userId).andReturn().getResponse().getContentAsString()).get("items");
    }

    protected static UUID idOf(ResultActions result) throws Exception {
        return UUID.fromString(
                JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asString());
    }

    /** Books and expects 201; returns the id of the appointment. */
    protected UUID bookOk(String userId, UUID slotId) throws Exception {
        return idOf(book(userId, slotId, key()).andExpect(status().isCreated()));
    }

    // --- slots ------------------------------------------------------------------------------------------------

    /** The slot of the point that starts at that local time of that local day (any slot row, free or full). */
    protected UUID slotId(Created point, LocalDate day, String localTime) {
        return jdbc.sql("SELECT id FROM slot WHERE point_id = ? AND starts_at = ?::timestamptz")
                .params(point.id(), startsAt(day, localTime)).query(UUID.class).single();
    }

    /** The free slots a donor sees for the point (GET /donation-points/{id}), in start order. */
    protected JsonNode freeSlotsOf(Created point) throws Exception {
        return JSON.readTree(one(point.id(), donor()).andReturn().getResponse().getContentAsString())
                .get("freeSlots");
    }

    /** Free places of a slot as the donor-facing API shows them; a full slot is not listed, so 0. */
    protected int freeAccordingToApi(Created point, UUID slotId) throws Exception {
        for (JsonNode slot : freeSlotsOf(point)) {
            if (slotId.toString().equals(slot.get("id").asString())) {
                return slot.get("free").asInt();
            }
        }
        return 0;
    }

    protected int booked(UUID slotId) {
        return jdbc.sql("SELECT booked FROM slot WHERE id = ?").param(slotId).query(Integer.class).single();
    }

    protected long bookedAppointments(UUID slotId) {
        return jdbc.sql("SELECT count(*) FROM appointment WHERE slot_id = ? AND status = 'BOOKED'")
                .param(slotId).query(Long.class).single();
    }

    protected long appointmentRows() {
        return jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single();
    }

    /** Every slot counter and every appointment row, to prove that a refused request changed nothing. */
    protected List<String> snapshot() {
        List<String> all = new ArrayList<>(jdbc.sql("SELECT 'slot ' || id || ' booked=' || booked || ' v=' || version "
                + "FROM slot ORDER BY id").query(String.class).list());
        all.addAll(jdbc.sql("SELECT 'appointment ' || id || ' ' || status || ' slot=' || coalesce(slot_id::text, '-') "
                + "|| ' v=' || version FROM appointment ORDER BY id").query(String.class).list());
        return all;
    }

    // --- parallel requests --------------------------------------------------------------------------------------

    /** What one request answered. */
    protected record Reply(int status, String body, String location, String etag, String retryAfter) {

        /** The problem type without its URL prefix (for example {@code slot-full}); null when there is no body. */
        String problem() {
            if (body == null || body.isBlank()) {
                return null;
            }
            JsonNode type = JSON.readTree(body).get("type");
            return type == null ? null : type.asString().substring(type.asString().lastIndexOf('/') + 1);
        }

        String appointmentId() {
            return JSON.readTree(body).get("id").asString();
        }
    }

    protected static Reply reply(ResultActions result) throws Exception {
        var response = result.andReturn().getResponse();
        return new Reply(response.getStatus(), response.getContentAsString(), response.getHeader("Location"),
                response.getHeader("ETag"), response.getHeader("Retry-After"));
    }

    /**
     * Runs the requests at the same instant (every thread waits at a barrier) and returns their answers in the order
     * of the tasks. No sleeps: only the database decides who wins.
     */
    protected static List<Reply> runTogether(List<Callable<Reply>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CyclicBarrier start = new CyclicBarrier(tasks.size());
            List<Future<Reply>> futures = new ArrayList<>();
            for (Callable<Reply> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await(60, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<Reply> replies = new ArrayList<>();
            for (Future<Reply> f : futures) {
                replies.add(f.get(120, TimeUnit.SECONDS));
            }
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    protected static long count(List<Reply> replies, int status) {
        return replies.stream().filter(r -> r.status() == status).count();
    }
}

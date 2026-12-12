package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Behaviour of the appointments API through the whole stack (status codes, headers, problem types, ownership). The
 * Gherkin scenarios of HU-03 are the acceptance tests of the test engineer, not these.
 */
class AppointmentsApiIT extends AbstractAppointmentsIT {

    private static final String APPOINTMENTS = "/api/v1/appointments";

    /** Free slots of the point, by start: [0] and [1] are today 14:00 and 15:00, [2] tomorrow 14:00. */
    private List<UUID> slots;

    @BeforeEach
    void aPointWithSlots() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        JsonNode free = JSON.readTree(one(point.id(), donor()).andReturn().getResponse().getContentAsString())
                .get("freeSlots");
        slots = free.valueStream().map(n -> UUID.fromString(n.get("id").asString())).toList();
        assertThat(slots).hasSizeGreaterThanOrEqualTo(3);
    }

    // --- who may call ---------------------------------------------------------------------------------------------

    @Test
    void withoutATokenEveryOperationAnswers401WithAnEmptyBody() throws Exception {
        UUID id = UUID.randomUUID();
        String body = json(Map.of("slotId", slots.get(0)));
        for (MockHttpServletRequestBuilder request : List.of(
                post(APPOINTMENTS).header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON).content(body),
                put(APPOINTMENTS + "/" + id).header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON).content(body),
                delete(APPOINTMENTS + "/" + id), get(APPOINTMENTS + "/me"), get(APPOINTMENTS + "/" + id))) {
            mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(content().string(""));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"recruitment", "administrator", "hospital", "logistics", "auditor", "agent"})
    void otherRolesGet403OnEveryOperationAndNothingIsBooked(String role) throws Exception {
        UUID id = UUID.randomUUID();
        String body = json(Map.of("slotId", slots.get(0)));
        for (MockHttpServletRequestBuilder request : List.of(
                post(APPOINTMENTS).header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON).content(body),
                put(APPOINTMENTS + "/" + id).header("If-Match", "\"0\"").contentType(MediaType.APPLICATION_JSON).content(body),
                delete(APPOINTMENTS + "/" + id), get(APPOINTMENTS + "/me"), get(APPOINTMENTS + "/" + id))) {
            mvc.perform(request.with(role(role))).andExpect(status().isForbidden()).andExpect(content().string(""));
        }
        assertThat(count("appointment")).isZero();
    }

    // --- booking ------------------------------------------------------------------------------------------------

    @Test
    void bookingAnswers201WithLocationEtagAndTheAppointmentWithItsPoint() throws Exception {
        String user = eligibleDonor();

        var response = book(user, slots.get(0), key()).andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.status").value("BOOKED"))
                .andExpect(jsonPath("$.pointName").value("Cruz Roja Quito"))
                .andExpect(jsonPath("$.pointAddress").value("Av. Colombia y Elia Liut"))
                .andExpect(jsonPath("$.slotId").value(slots.get(0).toString()))
                .andExpect(jsonPath("$.startsAt").value(startsAt(TODAY, "14:00")))
                .andExpect(jsonPath("$.etag").value("\"0\""))
                .andExpect(jsonPath("$.cancelReason").doesNotExist()).andReturn().getResponse();

        String id = JSON.readTree(response.getContentAsString()).get("id").asString();
        assertThat(response.getHeader("Location")).isEqualTo(APPOINTMENTS + "/" + id);
        assertThat(booked(slots.get(0))).isEqualTo(1);
    }

    @Test
    void repeatingTheRequestWithTheSameKeyAndSlotReturnsTheStoredAppointmentAndTakesNothingMore() throws Exception {
        String user = eligibleDonor();
        String key = key();
        String first = book(user, slots.get(0), key).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();

        String again = book(user, slots.get(0), key).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();

        assertThat(JSON.readTree(again)).isEqualTo(JSON.readTree(first));
        assertThat(booked(slots.get(0))).isEqualTo(1);
        assertThat(count("appointment")).isEqualTo(1);
    }

    @Test
    void theSameKeyForAnotherSlotIs422AndTakesNothing() throws Exception {
        String user = eligibleDonor();
        String key = key();
        book(user, slots.get(0), key).andExpect(status().isCreated());

        expectProblem(book(user, slots.get(1), key), 422, "idempotency-key-reused");

        assertThat(booked(slots.get(1))).isZero();
    }

    @Test
    void aMissingOrBlankKeyIs400AndAMalformedOneIs400WithItsOwnCode() throws Exception {
        String user = eligibleDonor();
        String body = json(Map.of("slotId", slots.get(0)));

        expectProblem(mvc.perform(post(APPOINTMENTS).with(token(user)).contentType(MediaType.APPLICATION_JSON)
                .content(body)), 400, "idempotency-key-required");
        expectProblem(book(user, slots.get(0), "   "), 400, "idempotency-key-required");
        expectProblem(book(user, slots.get(0), "short"), 400, "idempotency-key-invalid");
        expectProblem(book(user, slots.get(0), "x".repeat(65)), 400, "idempotency-key-invalid");
        expectProblem(book(user, slots.get(0), "bad key with spaces!"), 400, "idempotency-key-invalid");

        assertThat(count("appointment")).isZero();
    }

    @Test
    void aBodyWithoutAValidSlotIdIs400AndEchoesNothing() throws Exception {
        String user = eligibleDonor();
        for (String body : List.of("{}", "{\"slotId\":\"not-a-uuid-secret-value\"}", "")) {
            var result = mvc.perform(post(APPOINTMENTS).with(token(user)).header("Idempotency-Key", key())
                    .contentType(MediaType.APPLICATION_JSON).content(body));
            expectProblem(result, 400, "invalid-request");
            assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain("secret-value");
        }
    }

    @Test
    void anUnknownSlotIs404() throws Exception {
        expectProblem(book(eligibleDonor(), UUID.randomUUID(), key()), 404, "slot-not-found");
    }

    @Test
    void aCallerWithoutAProfileYetGets409DonorNotReadyWithRetryAfter() throws Exception {
        expectProblem(book(UUID.randomUUID().toString(), slots.get(0), key()), 409, "donor-not-ready")
                .andExpect(header().string("Retry-After", "5"));
        assertThat(booked(slots.get(0))).isZero();
    }

    @Test
    void aSecondActiveAppointmentIs409AlreadyBookedAndTheSlotIsNotTaken() throws Exception {
        String user = eligibleDonor();
        book(user, slots.get(0), key()).andExpect(status().isCreated());

        expectProblem(book(user, slots.get(2), key()), 409, "already-booked");

        assertThat(booked(slots.get(2))).isZero();
    }

    @Test
    void aFullSlotIs409SlotFull() throws Exception {
        for (int i = 0; i < 4; i++) {
            book(eligibleDonor(), slots.get(0), key()).andExpect(status().isCreated());
        }

        expectProblem(book(eligibleDonor(), slots.get(0), key()), 409, "slot-full");

        assertThat(booked(slots.get(0))).isEqualTo(4);
    }

    @Test
    void aDonorWaitingForADateGets422WithThatDateAndMayBookFromThen() throws Exception {
        LocalDate next = TODAY.plusDays(1);
        String user = donorWith(false, next);

        expectProblem(book(user, slots.get(0), key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(next.toString()));
        book(user, slots.get(2), key()).andExpect(status().isCreated());
    }

    @Test
    void aDeferredDonorWithNoDateGets422WithoutADate() throws Exception {
        expectProblem(book(donorWith(false, null), slots.get(0), key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").doesNotExist());
    }

    @Test
    void aSlotThatAlreadyStartedIs422() throws Exception {
        String user = eligibleDonor();
        // The place is taken with the database clock, so the slot must be in the real past.
        UUID past = UUID.randomUUID();
        jdbc.sql("INSERT INTO slot (id, point_id, starts_at, capacity, booked, version) "
                        + "SELECT ?, id, '2020-01-06T15:00:00Z', 4, 0, 0 FROM donation_point")
                .param(past).update();

        expectProblem(book(user, past, key()), 422, "slot-in-the-past");
    }

    @Test
    void aClosedPointIs422PointClosed() throws Exception {
        jdbc.sql("UPDATE donation_point SET status = 'CLOSED'").update();

        expectProblem(book(eligibleDonor(), slots.get(0), key()), 422, "point-closed");
    }

    // --- reading ------------------------------------------------------------------------------------------------

    @Test
    void myAppointmentsAreNewestFirstAndPagedWithAnEtagPerItem() throws Exception {
        String user = eligibleDonor();
        UUID first = idOf(book(user, slots.get(0), key()).andReturn());
        cancel(user, first).andExpect(status().isNoContent());
        UUID second = idOf(book(user, slots.get(2), key()).andReturn());

        mvc.perform(get(APPOINTMENTS + "/me").with(token(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second.toString()))
                .andExpect(jsonPath("$.items[0].status").value("BOOKED"))
                .andExpect(jsonPath("$.items[0].pointName").value("Cruz Roja Quito"))
                .andExpect(jsonPath("$.items[0].etag").value("\"0\""))
                .andExpect(jsonPath("$.items[1].id").value(first.toString()))
                .andExpect(jsonPath("$.items[1].status").value("CANCELLED"))
                .andExpect(jsonPath("$.items[1].cancelReason").value("DONOR"))
                .andExpect(jsonPath("$.items[1].etag").value("\"1\""))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(APPOINTMENTS + "/me?size=1").with(token(user)))
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.hasNext").value(true));
    }

    @Test
    void thePageSizeIsBoundedAndAnUnknownCallerGetsAnEmptyPage() throws Exception {
        expectProblem(mvc.perform(get(APPOINTMENTS + "/me?size=51").with(token(eligibleDonor()))), 400,
                "invalid-request");
        expectProblem(mvc.perform(get(APPOINTMENTS + "/me?page=-1").with(token(eligibleDonor()))), 400,
                "invalid-request");
        mvc.perform(get(APPOINTMENTS + "/me").with(token(UUID.randomUUID().toString())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void theOwnerReadsOneAppointmentWithItsEtagAndAnotherDonorGetsTheSame404AsForAMissingOne() throws Exception {
        String owner = eligibleDonor();
        UUID id = idOf(book(owner, slots.get(0), key()).andReturn());

        mvc.perform(get(APPOINTMENTS + "/" + id).with(token(owner))).andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\"")).andExpect(jsonPath("$.id").value(id.toString()));

        String foreign = mvc.perform(get(APPOINTMENTS + "/" + id).with(token(eligibleDonor()))).andReturn()
                .getResponse().getContentAsString();
        String missing = mvc.perform(get(APPOINTMENTS + "/" + UUID.randomUUID()).with(token(owner))).andReturn()
                .getResponse().getContentAsString();
        expectProblem(mvc.perform(get(APPOINTMENTS + "/" + id).with(token(eligibleDonor()))), 404,
                "appointment-not-found");
        // Identical except for `instance`, which is the requested path.
        assertThat(JSON.readTree(foreign).properties().stream().filter(e -> !e.getKey().equals("instance")).toList())
                .isEqualTo(JSON.readTree(missing).properties().stream().filter(e -> !e.getKey().equals("instance"))
                        .toList());
        expectProblem(mvc.perform(get(APPOINTMENTS + "/not-a-uuid").with(token(owner))), 400, "invalid-request");
    }

    // --- reschedule ---------------------------------------------------------------------------------------------

    @Test
    void reschedulingMovesThePlaceAndAnswersTheNewEtag() throws Exception {
        String user = eligibleDonor();
        UUID id = idOf(book(user, slots.get(0), key()).andReturn());

        reschedule(user, id, slots.get(2), "\"0\"").andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.slotId").value(slots.get(2).toString()))
                .andExpect(jsonPath("$.startsAt").value(startsAt(TODAY.plusDays(1), "14:00")));

        assertThat(booked(slots.get(0))).isZero();
        assertThat(booked(slots.get(2))).isEqualTo(1);
    }

    @Test
    void aMissingIfMatchIs428AndAStaleOrUnusableOneIs412AndNothingMoves() throws Exception {
        String user = eligibleDonor();
        UUID id = idOf(book(user, slots.get(0), key()).andReturn());

        expectProblem(reschedule(user, id, slots.get(2), null), 428, "if-match-required");
        expectProblem(reschedule(user, id, slots.get(2), "\"7\""), 412, "stale-appointment");
        expectProblem(reschedule(user, id, slots.get(2), "*"), 412, "stale-appointment");
        expectProblem(reschedule(user, id, slots.get(2), "W/\"0\""), 412, "stale-appointment");

        assertThat(booked(slots.get(0))).isEqualTo(1);
        assertThat(booked(slots.get(2))).isZero();
    }

    @Test
    void reschedulingAnotherDonorsAppointmentIs404EvenWithTheRightEtag() throws Exception {
        UUID id = idOf(book(eligibleDonor(), slots.get(0), key()).andReturn());

        expectProblem(reschedule(eligibleDonor(), id, slots.get(2), "\"0\""), 404, "appointment-not-found");
        expectProblem(reschedule(UUID.randomUUID().toString(), id, slots.get(2), "\"0\""), 404,
                "appointment-not-found");

        assertThat(booked(slots.get(0))).isEqualTo(1);
    }

    @Test
    void reschedulingToAFullOrUnknownSlotKeepsTheOldPlace() throws Exception {
        for (int i = 0; i < 4; i++) {
            book(eligibleDonor(), slots.get(2), key()).andExpect(status().isCreated());
        }
        String user = eligibleDonor();
        UUID id = idOf(book(user, slots.get(0), key()).andReturn());

        expectProblem(reschedule(user, id, slots.get(2), "\"0\""), 409, "slot-full");
        expectProblem(reschedule(user, id, UUID.randomUUID(), "\"0\""), 404, "slot-not-found");

        assertThat(booked(slots.get(0))).isEqualTo(1);
    }

    // --- cancel -------------------------------------------------------------------------------------------------

    @Test
    void cancellingFreesThePlaceAndTwiceIsStill204() throws Exception {
        String user = eligibleDonor();
        UUID id = idOf(book(user, slots.get(0), key()).andReturn());

        cancel(user, id).andExpect(status().isNoContent()).andExpect(content().string(""));
        cancel(user, id).andExpect(status().isNoContent());

        assertThat(booked(slots.get(0))).isZero();
        assertThat(jdbc.sql("SELECT status FROM appointment WHERE id = ?").param(id).query(String.class).single())
                .isEqualTo("CANCELLED");
    }

    @Test
    void cancellingAnotherDonorsOrAnUnknownAppointmentIs404AndChangesNothing() throws Exception {
        UUID id = idOf(book(eligibleDonor(), slots.get(0), key()).andReturn());

        expectProblem(cancel(eligibleDonor(), id), 404, "appointment-not-found");
        expectProblem(cancel(UUID.randomUUID().toString(), id), 404, "appointment-not-found");
        expectProblem(cancel(eligibleDonor(), UUID.randomUUID()), 404, "appointment-not-found");

        assertThat(booked(slots.get(0))).isEqualTo(1);
    }

    @Test
    void anAppointmentWhoseSlotStartedCannotBeCancelled() throws Exception {
        String user = eligibleDonor();
        UUID id = idOf(book(user, slots.get(0), key()).andReturn());
        // "Started" is the database clock's call, so the slot (and the appointment that copies its start) moves into
        // the past of the database; moving the service clock would change nothing.
        jdbc.sql("UPDATE slot SET starts_at = now() - interval '1 hour' WHERE id = ?").param(slots.get(0)).update();
        jdbc.sql("UPDATE appointment SET starts_at = now() - interval '1 hour' WHERE id = ?").param(id).update();

        expectProblem(cancel(user, id), 422, "slot-in-the-past");

        assertThat(booked(slots.get(0))).isEqualTo(1);
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static JwtRequestPostProcessor token(String userId) {
        return jwt().jwt(j -> j.subject(userId)).authorities(new SimpleGrantedAuthority("ROLE_donor"));
    }

    private String eligibleDonor() {
        return donorWith(true, null);
    }

    private String donorWith(boolean eligible, LocalDate nextDate) {
        String userId = UUID.randomUUID().toString();
        jdbc.sql("INSERT INTO eligibility (donor_id, user_id, eligible, next_date, profile_complete, "
                        + "aggregate_version) VALUES (?, ?, ?, ?, true, 1)")
                .params(UUID.randomUUID(), userId, eligible, nextDate).update();
        return userId;
    }

    private ResultActions book(String userId, UUID slotId, String key) throws Exception {
        return mvc.perform(post(APPOINTMENTS).with(token(userId)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("slotId", slotId))));
    }

    private ResultActions reschedule(String userId, UUID id, UUID slotId, String ifMatch) throws Exception {
        MockHttpServletRequestBuilder request = put(APPOINTMENTS + "/" + id).with(token(userId))
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("slotId", slotId)));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    private ResultActions cancel(String userId, UUID id) throws Exception {
        return mvc.perform(delete(APPOINTMENTS + "/" + id).with(token(userId)));
    }

    private static UUID idOf(org.springframework.test.web.servlet.MvcResult result) throws Exception {
        return UUID.fromString(JSON.readTree(result.getResponse().getContentAsString()).get("id").asString());
    }

    private int booked(UUID slotId) {
        return jdbc.sql("SELECT booked FROM slot WHERE id = ?").param(slotId).query(Integer.class).single();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }
}

package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * GET /api/v1/appointments?pointId&date: the staff list of a point and day (YAW-240). Appointments are written
 * directly because "today" is the database clock, which the 2090 test clock does not move.
 */
class IntakeListIT extends AbstractBookingAcceptanceIT {

    private static final Set<String> ITEM_PROPERTIES = Set.of("appointmentId", "donorId", "startsAt", "status",
            "profileComplete", "eligibleToday", "donationId");

    private ResultActions listFor(UUID pointId, Object date, String extra) throws Exception {
        return mvc.perform(get(APPOINTMENTS + "?pointId=" + pointId + "&date=" + date + extra).with(recruitment()));
    }

    private JsonNode itemsOf(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("items");
    }

    // --- roles ------------------------------------------------------------------------------------------------

    @Test
    void onlyRecruitmentMayListAndTheDonorEndpointsAreNotShadowed() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        UUID appointment = appointmentToday(point.id(), donor);
        String url = APPOINTMENTS + "?pointId=" + point.id() + "&date=" + dbToday();

        mvc.perform(get(url).with(recruitment())).andExpect(status().isOk());
        mvc.perform(get(url).with(token(donor))).andExpect(status().isForbidden());
        mvc.perform(get(url).with(administrator())).andExpect(status().isForbidden());
        mvc.perform(get(url).with(role("logistics"))).andExpect(status().isForbidden());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());

        // The donor's own endpoints still answer the donor, and staff still do not reach them.
        mine(donor).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(appointment.toString()));
        getOne(donor, appointment).andExpect(status().isOk());
        mvc.perform(get(APPOINTMENTS + "/me").with(recruitment())).andExpect(status().isForbidden());
    }

    // --- validation -------------------------------------------------------------------------------------------

    @Test
    void aMissingOrMalformedParameterIs400InvalidRequest() throws Exception {
        UUID point = create(fixedBody("Cruz Roja Quito")).id();

        expectProblem(mvc.perform(get(APPOINTMENTS + "?date=" + dbToday()).with(recruitment())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("pointId"));
        expectProblem(mvc.perform(get(APPOINTMENTS + "?pointId=" + point).with(recruitment())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("date"));
        expectProblem(mvc.perform(get(APPOINTMENTS).with(recruitment())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields.length()").value(2));
        expectProblem(listFor(point, "not-a-date", ""), 400, "invalid-request");
        expectProblem(mvc.perform(get(APPOINTMENTS + "?pointId=nope&date=" + dbToday()).with(recruitment())), 400,
                "invalid-request");
        expectProblem(listFor(point, dbToday(), "&size=51"), 400, "invalid-request");
        expectProblem(listFor(point, dbToday(), "&size=0"), 400, "invalid-request");
        expectProblem(listFor(point, dbToday(), "&page=-1"), 400, "invalid-request");
    }

    @Test
    void anUnknownPointIs404() throws Exception {
        expectProblem(listFor(UUID.randomUUID(), dbToday(), ""), 404, "point-not-found");
    }

    /**
     * The date must be today by the database clock, the day before or the day after. Out of range is a request
     * parameter problem, like a malformed date, so 400 {@code invalid-request} with the field {@code date} (not 422,
     * which this service keeps for business rules); it is decided before the point is looked up.
     */
    @Test
    void aDateMoreThanOneDayFromTodayIs400InvalidRequestOnTheDateField() throws Exception {
        assumeFarFromLocalMidnight();
        UUID point = create(fixedBody("Cruz Roja Quito")).id();
        LocalDate today = dbToday();

        for (int offset : new int[] {-1, 0, 1}) {
            listFor(point, today.plusDays(offset), "").andExpect(status().isOk());
        }
        for (int offset : new int[] {-2, 2, 30, -365}) {
            expectProblem(listFor(point, today.plusDays(offset), ""), 400, "invalid-request")
                    .andExpect(jsonPath("$.fields.length()").value(1)).andExpect(jsonPath("$.fields[0]").value("date"));
        }
        // An unknown point with an out-of-range date is still the parameter problem.
        expectProblem(listFor(UUID.randomUUID(), today.plusDays(5), ""), 400, "invalid-request");
    }

    @Test
    void eligibleTodayIsFalseWhenThisServiceRecordedADonationWithinTheMinimumIntervalWhateverTheProjectionSays()
            throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String recent = eligibleDonor();
        insertCompletedDonation(point.id(), recent, dbToday().minusDays(30));
        UUID recentAppointment = appointmentToday(point.id(), recent);
        String old = eligibleDonor();
        insertCompletedDonation(point.id(), old, dbToday().minusMonths(4));
        UUID oldAppointment = appointmentToday(point.id(), old);
        String never = eligibleDonor();
        UUID neverAppointment = appointmentToday(point.id(), never);

        JsonNode items = itemsOf(listFor(point.id(), dbToday(), "").andExpect(status().isOk()));

        assertThat(items).hasSize(3);
        for (JsonNode item : items) {
            boolean expected = !item.get("appointmentId").asString().equals(recentAppointment.toString());
            assertThat(item.get("eligibleToday").asBoolean()).as(item.get("appointmentId").asString())
                    .isEqualTo(expected);
        }
        assertThat(items).extracting(i -> i.get("appointmentId").asString())
                .containsExactlyInAnyOrder(recentAppointment.toString(), oldAppointment.toString(),
                        neverAppointment.toString());
    }

    // --- content ----------------------------------------------------------------------------------------------

    @Test
    void listsEveryStatusExceptCancelledOfThatPointAndDayByStartTimeWithTheFlagsForTheDesk() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        Created other = create(fixedBody("Otro punto"));

        String ready = eligibleDonor();
        UUID first = appointmentToday(point.id(), ready);
        String incomplete = eligibleDonor();
        jdbc.sql("UPDATE eligibility SET profile_complete = false WHERE user_id = ?").param(incomplete).update();
        UUID second = appointmentToday(point.id(), incomplete);
        String deferred = donorWith(false, dbToday().plusDays(30));
        UUID third = appointmentToday(point.id(), deferred);
        String done = eligibleDonor();
        UUID completed = appointmentToday(point.id(), done);
        intake(completed, key()).andExpect(status().isCreated());
        String noShow = eligibleDonor();
        UUID missed = appointmentOn(point.id(), noShow, "NO_SHOW", 0, true);
        // Not listed: cancelled, another point, another day.
        appointmentOn(point.id(), eligibleDonor(), "CANCELLED", 0, true);
        appointmentToday(other.id(), eligibleDonor());
        appointmentOn(point.id(), eligibleDonor(), "BOOKED", 1, true);
        // A donor whose profile has not reached this service: listed, flags false.
        String unknown = eligibleDonor();
        UUID fifth = appointmentToday(point.id(), unknown);
        jdbc.sql("DELETE FROM eligibility WHERE user_id = ?").param(unknown).update();

        JsonNode items = itemsOf(listFor(point.id(), dbToday(), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(false)));

        assertThat(items).extracting(i -> i.get("appointmentId").asString()).containsExactly(first.toString(),
                second.toString(), third.toString(), completed.toString(), missed.toString(), fifth.toString());
        assertThat(items.get(0).get("status").asString()).isEqualTo("BOOKED");
        assertThat(items.get(0).get("profileComplete").asBoolean()).isTrue();
        assertThat(items.get(0).get("eligibleToday").asBoolean()).isTrue();
        assertThat(items.get(0).has("donationId")).isFalse();
        assertThat(items.get(1).get("profileComplete").asBoolean()).isFalse();
        assertThat(items.get(1).get("eligibleToday").asBoolean()).isTrue();
        assertThat(items.get(2).get("eligibleToday").asBoolean()).isFalse();
        assertThat(items.get(3).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(items.get(3).get("donationId").asString()).isEqualTo(jdbc
                .sql("SELECT id FROM donation WHERE appointment_id = ?").param(completed).query(UUID.class).single()
                .toString());
        assertThat(items.get(4).get("status").asString()).isEqualTo("NO_SHOW");
        assertThat(items.get(5).get("profileComplete").asBoolean()).isFalse();
        assertThat(items.get(5).get("eligibleToday").asBoolean()).isFalse();
        for (JsonNode item : items) {
            assertThat(item.get("startsAt").asString()).isNotBlank();
        }
    }

    @Test
    void theResponseCarriesOnlyTheAllowedProperties() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        UUID done = appointmentToday(point.id(), donor);
        intake(done, key()).andExpect(status().isCreated());
        appointmentToday(point.id(), eligibleDonor());

        var response = listFor(point.id(), dbToday(), "").andReturn().getResponse();
        JsonNode body = JSON.readTree(response.getContentAsString());

        assertThat(body.propertyNames()).containsExactlyInAnyOrder("items", "page", "size", "hasNext");
        assertThat(body.get("items")).hasSize(2);
        for (JsonNode item : body.get("items")) {
            assertThat(item.propertyNames()).isSubsetOf(ITEM_PROPERTIES);
            assertThat(item.propertyNames()).contains("appointmentId", "donorId", "startsAt", "status",
                    "profileComplete", "eligibleToday");
        }
        // No name, contact data, address of the point or Keycloak subject anywhere in the text.
        assertThat(response.getContentAsString()).doesNotContain(donor).doesNotContain("Cruz Roja")
                .doesNotContainIgnoringCase("name").doesNotContainIgnoringCase("email")
                .doesNotContainIgnoringCase("phone").doesNotContain("@");
    }

    @Test
    void pagesAreCappedAtFiftyAndPageThroughEveryRowOnce() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 52; i++) {
            expected.add(appointmentToday(point.id(), eligibleDonor()).toString());
        }

        JsonNode firstPage = itemsOf(listFor(point.id(), dbToday(), "&size=50&page=0")
                .andExpect(jsonPath("$.hasNext").value(true)).andExpect(jsonPath("$.size").value(50)));
        JsonNode secondPage = itemsOf(listFor(point.id(), dbToday(), "&size=50&page=1")
                .andExpect(jsonPath("$.hasNext").value(false)));

        assertThat(firstPage).hasSize(50);
        assertThat(secondPage).hasSize(2);
        List<String> seen = new ArrayList<>();
        firstPage.forEach(i -> seen.add(i.get("appointmentId").asString()));
        secondPage.forEach(i -> seen.add(i.get("appointmentId").asString()));
        assertThat(seen).containsExactlyElementsOf(expected);
        // The default page size is 20.
        assertThat(itemsOf(listFor(point.id(), dbToday(), ""))).hasSize(20);
    }

    @Test
    void theStartTimeIsAnsweredFromTheAppointmentEvenWhenItsSlotRowIsGone() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID completed = appointmentToday(point.id(), eligibleDonor());
        intake(completed, key()).andExpect(status().isCreated());
        String expectedStart = jdbc.sql("SELECT to_char(starts_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI')"
                + " FROM appointment WHERE id = ?").param(completed).query(String.class).single();
        // A slot row deleted later leaves slot_id NULL (ON DELETE SET NULL); the appointment keeps its start.
        jdbc.sql("DELETE FROM slot WHERE id = (SELECT slot_id FROM appointment WHERE id = ?)").param(completed).update();
        assertThat(jdbc.sql("SELECT slot_id FROM appointment WHERE id = ?").param(completed).query().singleRow()
                .get("slot_id")).isNull();

        JsonNode items = itemsOf(listFor(point.id(), dbToday(), "").andExpect(status().isOk()));

        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("startsAt").asString()).startsWith(expectedStart);
        assertThat(items.get(0).get("status").asString()).isEqualTo("COMPLETED");
    }
}

package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.application.UnitLifecycleService;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The history of a unit ({@code GET /api/v1/units/{id}/history}) through the whole stack: every change of state is
 * kept with where it came from, where it went, who did it and when, and a discard with its reason and note. The units
 * are moved the way production moves them: a recorded donation, staff over REST, the saga and the expiry job.
 */
class UnitHistoryApiIT extends AbstractInventoryIT {

    private static final String UNITS = "/api/v1/units";
    private static final UUID BANK = UUID.randomUUID();
    private static final Instant DONATED = NOW.minusSeconds(600);
    private static final String ANA = "0b7f6a3e-58c1-4a0e-9c36-1f2d3e4a5b6c";
    private static final String LUIS = "5d1c9e77-2f40-4b8a-8a51-7c6b5a493827";

    @Autowired UnitLifecycleService lifecycle;
    @Autowired ReservationService reservations;

    private static JwtRequestPostProcessor logisticsAs(String subject) {
        return jwt().jwt(j -> j.subject(subject)).authorities(new SimpleGrantedAuthority("ROLE_logistics"));
    }

    /** A unit born the way production creates it: from a recorded donation, in QUARANTINE. */
    private UUID collected() {
        return lifecycle.registerFromDonation(UUID.randomUUID(), UUID.randomUUID(), BANK, DONATED).orElseThrow().id();
    }

    private ResultActions release(UUID unit, String who, String ifMatch, String bloodType) throws Exception {
        return mvc.perform(post(UNITS + "/" + unit + "/release").with(logisticsAs(who)).header("If-Match", ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"" + bloodType + "\"}"));
    }

    private ResultActions changeState(UUID unit, String who, String ifMatch, String body) throws Exception {
        return mvc.perform(patch(UNITS + "/" + unit + "/state").with(logisticsAs(who)).header("If-Match", ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions history(UUID unit) throws Exception {
        return mvc.perform(get(UNITS + "/" + unit + "/history").with(auditor()));
    }

    private long historyRows(UUID unit) {
        return jdbc.sql("SELECT count(*) FROM unit_status_history WHERE unit_id = ?").param(unit).query(Long.class)
                .single();
    }

    @Test
    void theHistoryTellsEveryChangeWithWhoDidItWhenAndWhyItWasDiscarded() throws Exception {
        UUID unit = collected();
        Instant released = NOW.plus(Duration.ofHours(1));
        Instant discarded = NOW.plus(Duration.ofHours(2));
        moveClockTo(released);
        release(unit, ANA, "\"0\"", "O_POS").andExpect(status().isOk());
        moveClockTo(discarded);
        changeState(unit, LUIS, "\"1\"", "{\"status\":\"DISCARDED\",\"reason\":\"DAMAGED\",\"note\":\" bag torn \"}")
                .andExpect(status().isOk());

        history(unit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitId").value(unit.toString()))
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items", hasSize(3)))
                // Oldest first. The unit was created by the donation event: nobody was signed in.
                .andExpect(jsonPath("$.items[0].from").doesNotExist())
                .andExpect(jsonPath("$.items[0].to").value("QUARANTINE"))
                .andExpect(jsonPath("$.items[0].actor").value("system"))
                .andExpect(jsonPath("$.items[0].at").value(NOW.toString()))
                .andExpect(jsonPath("$.items[0].reason").doesNotExist())
                .andExpect(jsonPath("$.items[1].from").value("QUARANTINE"))
                .andExpect(jsonPath("$.items[1].to").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[1].actor").value(ANA))
                .andExpect(jsonPath("$.items[1].at").value(released.toString()))
                .andExpect(jsonPath("$.items[1].reason").doesNotExist())
                .andExpect(jsonPath("$.items[1].note").doesNotExist())
                // The discard: its date, its reason, the note as stored and the staff member who did it.
                .andExpect(jsonPath("$.items[2].from").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[2].to").value("DISCARDED"))
                .andExpect(jsonPath("$.items[2].reason").value("DAMAGED"))
                .andExpect(jsonPath("$.items[2].note").value("bag torn"))
                .andExpect(jsonPath("$.items[2].actor").value(LUIS))
                .andExpect(jsonPath("$.items[2].at").value(discarded.toString()))
                // No donor in the history either (LOPDP).
                .andExpect(jsonPath("$.items[0].donorId").doesNotExist());
    }

    @Test
    void aQuarantineTellsWhyAStaffMemberWithTheirNoteOrAColdChainExcursionWithItsId() throws Exception {
        UUID fridge = UUID.randomUUID();
        UUID excursion = UUID.randomUUID();
        UUID blockedByStaff = collected();
        UUID blockedByExcursion = collected();
        release(blockedByStaff, ANA, "\"0\"", "O_POS").andExpect(status().isOk());
        lifecycle.release(blockedByExcursion, 0, BloodType.O_POS, fridge);

        changeState(blockedByStaff, LUIS, "\"1\"", "{\"status\":\"QUARANTINE\",\"note\":\" label unreadable \"}")
                .andExpect(status().isOk());
        assertThat(lifecycle.blockFridge(fridge, excursion)).isEqualTo(1);

        history(blockedByStaff)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                // The creation in QUARANTINE is not a block: it has no reason.
                .andExpect(jsonPath("$.items[0].reason").doesNotExist())
                .andExpect(jsonPath("$.items[2].from").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[2].to").value("QUARANTINE"))
                .andExpect(jsonPath("$.items[2].reason").value("MANUAL"))
                .andExpect(jsonPath("$.items[2].note").value("label unreadable"))
                .andExpect(jsonPath("$.items[2].excursionId").doesNotExist())
                .andExpect(jsonPath("$.items[2].actor").value(LUIS));
        history(blockedByExcursion)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[2].to").value("QUARANTINE"))
                .andExpect(jsonPath("$.items[2].reason").value("COLD_CHAIN_EXCURSION"))
                .andExpect(jsonPath("$.items[2].excursionId").value(excursion.toString()))
                .andExpect(jsonPath("$.items[2].note").doesNotExist())
                .andExpect(jsonPath("$.items[2].actor").value("system"));
    }

    @Test
    void theSagaAndTheExpiryJobAreInTheHistoryAsSystemAndTheHistoryIsPaged() throws Exception {
        UUID unit = collected();
        release(unit, ANA, "\"0\"", "AB_NEG").andExpect(status().isOk());
        UUID reservation = UUID.randomUUID();
        reservations.reserve(new ReserveRequest(reservation, UUID.randomUUID(), null, BloodType.AB_NEG,
                Component.WHOLE_BLOOD, 1));
        reservations.release(reservation);
        Instant afterExpiry = DONATED.plus(Component.WHOLE_BLOOD.shelfLife()).plusSeconds(1);
        moveClockTo(afterExpiry);
        assertThat(lifecycle.expireBatch()).isEqualTo(1);

        history(unit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].to",
                        contains("QUARANTINE", "AVAILABLE", "RESERVED", "AVAILABLE", "DISCARDED")))
                .andExpect(jsonPath("$.items[2].from").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[3].from").value("RESERVED"))
                .andExpect(jsonPath("$.items[*].actor", contains("system", ANA, "system", "system", "system")))
                // Discarded by the expiry job: the reason says so and the date is when the job ran.
                .andExpect(jsonPath("$.items[4].reason").value("EXPIRED"))
                .andExpect(jsonPath("$.items[4].at").value(afterExpiry.toString()))
                .andExpect(jsonPath("$.items[4].note").doesNotExist())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.totalPages").value(1));

        mvc.perform(get(UNITS + "/" + unit + "/history").with(logistics()).param("size", "2").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].to").value("DISCARDED"))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.totalPages").value(3));
    }

    @Test
    void aChangeThatIsRefusedLeavesNoTraceInTheHistory() throws Exception {
        UUID unit = collected();
        release(unit, ANA, "\"0\"", "O_POS").andExpect(status().isOk());

        // Stale version, a transition that does not exist and a discard without a reason: nothing happened.
        expectProblem(changeState(unit, LUIS, "\"0\"", "{\"status\":\"QUARANTINE\"}"), 412, "stale-unit");
        expectProblem(release(unit, LUIS, "\"1\"", "O_POS"), 409, "invalid-unit-transition");
        expectProblem(changeState(unit, LUIS, "\"1\"", "{\"status\":\"DISCARDED\"}"), 422,
                "discard-reason-required");

        history(unit).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[*].actor", contains("system", ANA)));
        assertThat(historyRows(unit)).isEqualTo(2);
    }

    @Test
    void aUnitWithoutRecordedChangesHasAnEmptyHistory() throws Exception {
        // Written straight to the table, as a unit that existed before the history did and was not back-filled.
        UUID unit = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, BANK, NOW.plus(Duration.ofDays(5)),
                null);

        history(unit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitId").value(unit.toString()))
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void theMigrationGivesAUnitThatAlreadyExistedItsCurrentStateWithTheDateAndReasonOfItsDiscard() throws Exception {
        UUID discardedBefore = unit(UnitStatus.DISCARDED, BloodType.O_POS, Component.RBC, BANK,
                NOW.plus(Duration.ofDays(5)), null);
        Instant lastChange = NOW.minus(Duration.ofDays(3));
        jdbc.sql("UPDATE blood_unit SET discard_note = 'fell', updated_at = ? WHERE id = ?")
                .params(lastChange.atOffset(ZoneOffset.UTC), discardedBefore).update();
        // The back-fill of V2, exactly as the migration file has it (Flyway ran it on an empty table).
        String migration = new String(getClass().getResourceAsStream("/db/migration/V2__unit_status_history.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        jdbc.sql(migration.substring(migration.indexOf("INSERT INTO unit_status_history"))).update();

        history(discardedBefore)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].from").doesNotExist())
                .andExpect(jsonPath("$.items[0].to").value("DISCARDED"))
                .andExpect(jsonPath("$.items[0].reason").value("DAMAGED"))
                .andExpect(jsonPath("$.items[0].note").value("fell"))
                .andExpect(jsonPath("$.items[0].actor").value("migration"))
                .andExpect(jsonPath("$.items[0].at").value(lastChange.toString()));
    }

    @Test
    void anUnknownUnitIs404AndAMalformedIdOrPageIs400() throws Exception {
        UUID unit = collected();

        expectProblem(history(UUID.randomUUID()), 404, "unit-not-found");
        expectProblem(mvc.perform(get(UNITS + "/not-a-uuid/history").with(auditor())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("id")));
        expectProblem(mvc.perform(get(UNITS + "/" + unit + "/history").with(auditor()).param("size", "51")), 400,
                "invalid-request").andExpect(jsonPath("$.fields", contains("size")));
        expectProblem(mvc.perform(get(UNITS + "/" + unit + "/history").with(auditor()).param("page", "-1")), 400,
                "invalid-request").andExpect(jsonPath("$.fields", contains("page")));
    }
}

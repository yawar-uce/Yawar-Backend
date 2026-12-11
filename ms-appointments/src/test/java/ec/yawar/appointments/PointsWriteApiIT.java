package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.time.DayOfWeek;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

/** Behaviour of POST and PUT of the donation points API: headers, validation, business rules and concurrency. */
class PointsWriteApiIT extends AbstractAppointmentsIT {

    private static final String LEAK = "LEAK-7f3a";

    @Autowired DataSource dataSource;

    private ResultActions submit(Map<String, Object> body) throws Exception {
        return mvc.perform(post(POINTS).with(recruitment()).contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    private ResultActions postRaw(String rawBody) throws Exception {
        return mvc.perform(post(POINTS).with(recruitment()).contentType(MediaType.APPLICATION_JSON)
                .content(rawBody));
    }

    private long points() {
        return jdbc.sql("SELECT count(*) FROM donation_point").query(Long.class).single();
    }

    private String stored(UUID id) {
        return jdbc.sql("SELECT name || '/' || status || '/' || version FROM donation_point WHERE id = ?")
                .param(id).query(String.class).single();
    }

    // --- create -----------------------------------------------------------------------------------------------

    @Test
    void createAnswers201WithLocationEtagAndTheNewPointWithItsFreeSlots() throws Exception {
        var response = submit(fixedBody("Cruz Roja Quito"))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(header().string("Location", containsString(POINTS + "/")))
                .andExpect(jsonPath("$.type").value("FIXED"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.lat").value(-0.2102))
                .andExpect(jsonPath("$.lon").value(-78.5043))
                .andExpect(jsonPath("$.freeSlots", hasSize(14)))
                .andReturn().getResponse();

        String location = response.getHeader("Location");
        one(UUID.fromString(location.substring(location.lastIndexOf('/') + 1)), donor())
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"0\""));
    }

    @Test
    void createWithAMissingRequiredFieldAnswers400NamingTheFieldAndSavesNothing() throws Exception {
        Map<String, Object> noName = fixedBody("x");
        noName.remove("name");
        Map<String, Object> noType = fixedBody("Sin tipo");
        noType.remove("type");

        expectProblem(submit(noName), 400, "invalid-request").andExpect(jsonPath("$.fields[0]").value("name"));
        expectProblem(submit(noType), 400, "invalid-request").andExpect(jsonPath("$.fields[0]").value("type"));
        expectProblem(submit(body("FIXED", "Sin horario", null, null, List.of())), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("schedules"));
        assertThat(points()).isZero();
    }

    @Test
    void createWithValuesOutOfRangeAnswers400AndDoesNotEchoWhatWasSent() throws Exception {
        Map<String, Object> tooLong = fixedBody(LEAK + "x".repeat(121));
        Map<String, Object> badLat = fixedBody("Latitud");
        badLat.put("lat", 95.5);
        Map<String, Object> badSlot = body("FIXED", "Cupo", null, null,
                List.of(window(DayOfWeek.MONDAY, "08:00", "12:00", 30, 501)));

        for (Map<String, Object> request : List.of(tooLong, badLat, badSlot)) {
            String answer = expectProblem(submit(request), 400, "invalid-request").andReturn().getResponse()
                    .getContentAsString();
            assertThat(answer).doesNotContain(LEAK).doesNotContain("95.5").doesNotContain("501");
        }
        expectProblem(submit(tooLong), 400, "invalid-request").andExpect(jsonPath("$.fields[0]").value("name"));
        expectProblem(submit(badLat), 400, "invalid-request").andExpect(jsonPath("$.fields[0]").value("lat"));
        assertThat(points()).isZero();
    }

    @Test
    void createWithMalformedJsonOrAnUnknownTypeAnswers400WithoutEchoingTheInput() throws Exception {
        String malformed = expectProblem(postRaw("{\"name\": \"" + LEAK), 400, "invalid-request")
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> unknownType = fixedBody("Tipo raro");
        unknownType.put("type", LEAK);
        String badEnum = expectProblem(submit(unknownType), 400, "invalid-request")
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> badDate = driveBody("Fecha", TODAY, TODAY);
        badDate.put("validFrom", LEAK);
        String badDateAnswer = expectProblem(submit(badDate), 400, "invalid-request")
                .andReturn().getResponse().getContentAsString();

        assertThat(malformed).doesNotContain(LEAK);
        assertThat(badEnum).doesNotContain(LEAK);
        assertThat(badDateAnswer).doesNotContain(LEAK);
        assertThat(points()).isZero();
    }

    @Test
    void createATemporaryPointWithoutValidityWindowAnswers422InvalidPointWithTheReason() throws Exception {
        expectProblem(submit(body("TEMPORARY", "Jornada", null, null, afternoons())), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("a temporary point needs a validity window"));
        assertThat(points()).isZero();
    }

    @Test
    void createAFixedPointWithValidityDatesAnswers422InvalidPointWithTheReason() throws Exception {
        expectProblem(submit(body("FIXED", "Fijo", TODAY, TODAY.plusDays(3), afternoons())), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("a fixed point has no validity window"));
        assertThat(points()).isZero();
    }

    @Test
    void createWithAWindowThatEndsBeforeItStartsOrOverlappingSchedulesAnswers422() throws Exception {
        expectProblem(submit(driveBody("Al revés", TODAY.plusDays(3), TODAY)), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("the validity window must end on or after its start"));
        expectProblem(submit(body("FIXED", "Solapado", null, null, List.of(
                        window(DayOfWeek.MONDAY, "08:00", "12:00", 60, 3),
                        window(DayOfWeek.MONDAY, "11:00", "13:00", 60, 3)))), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("schedules of the same day must not overlap"));
        expectProblem(submit(body("FIXED", "Ventana", null, null,
                        List.of(window(DayOfWeek.MONDAY, "08:00", "09:00", 25, 3)))), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("the opening window must be a multiple of the slot length"));
        assertThat(points()).isZero();
    }

    @Test
    void createADriveThatAlreadyEndedAnswers422InvalidPointAndSavesNothing() throws Exception {
        expectProblem(submit(driveBody("Pasada", TODAY.minusDays(3), TODAY.minusDays(1))), 422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("the validity end date must not be in the past"));
        assertThat(points()).isZero();

        // Its last day may be today.
        submit(driveBody("Termina hoy", TODAY.minusDays(3), TODAY)).andExpect(status().isCreated());
        assertThat(points()).isEqualTo(1);
    }

    @Test
    void createWithASlotShorterThanFiveMinutesAnswers400() throws Exception {
        expectProblem(submit(body("FIXED", "Corto", null, null,
                List.of(window(DayOfWeek.MONDAY, "08:00", "09:00", 4, 3)))), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("schedules[0].slotMinutes"));
        assertThat(points()).isZero();
    }

    // --- edit: preconditions ----------------------------------------------------------------------------------

    @Test
    void editWithoutIfMatchAnswers428IfMatchRequiredAndChangesNothing() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));

        expectProblem(putPoint(point.id(), null, edit(fixedBody("Otro nombre"), null), recruitment()), 428,
                "if-match-required");
        expectProblem(putPoint(point.id(), "  ", edit(fixedBody("Otro nombre"), null), recruitment()), 428,
                "if-match-required");

        assertThat(stored(point.id())).isEqualTo("Cruz Roja Quito/ACTIVE/0");
    }

    @Test
    void editWithAStaleEtagAnswers412StalePointAndTheNewVersionIsKept() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        putAsStaff(point, edit(fixedBody("Primera edición"), null)).andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""));

        // The second editor still holds the ETag of the creation.
        expectProblem(putAsStaff(point, edit(fixedBody("Segunda edición"), null)), 412, "stale-point");
        // Only the strong single form "<version>" matches, as in the appointments API: a weak validator, a list that
        // contains the current ETag, *, an unquoted number and garbage all answer 412.
        for (String notStrongSingle : List.of("W/\"1\"", "\"0\", \"1\"", "*", "1", "\"abc\"", "\"\"")) {
            expectProblem(putPoint(point.id(), notStrongSingle, edit(fixedBody("Rechazada"), null), recruitment()),
                    412, "stale-point");
        }

        assertThat(stored(point.id())).isEqualTo("Primera edición/ACTIVE/1");
        // The current ETag, strong and alone, is accepted (surrounding spaces do not matter).
        putPoint(point.id(), " \"1\" ", edit(fixedBody("Tercera edición"), null), recruitment())
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""));
    }

    /**
     * Two staff members edit the same version at the same moment: the database decides (conditional UPDATE on
     * version), so exactly one wins and the other is told the point changed. A barrier lines both requests up; there
     * is no sleep, and whichever interleaving happens (check before or after the other commit, or waiting on the
     * row lock) the outcome is the same. Repeated rounds make the real overlap likely without making the test slow.
     */
    @Test
    void twoParallelEditsWithTheSameEtagGiveExactlyOne200AndOne412() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            String etag = point.etag();
            for (int round = 1; round <= 5; round++) {
                CyclicBarrier together = new CyclicBarrier(2);
                String current = etag;
                List<Future<MockHttpServletResponse>> calls = new ArrayList<>();
                for (String name : List.of("Edición A " + round, "Edición B " + round)) {
                    calls.add(pool.submit(() -> {
                        together.await(10, TimeUnit.SECONDS);
                        return putPoint(point.id(), current, edit(fixedBody(name), null), recruitment())
                                .andReturn().getResponse();
                    }));
                }
                List<MockHttpServletResponse> answers = new ArrayList<>();
                for (Future<MockHttpServletResponse> call : calls) {
                    answers.add(call.get(30, TimeUnit.SECONDS));
                }

                List<Integer> statuses = answers.stream().map(MockHttpServletResponse::getStatus).sorted().toList();
                // 412 is the expected loser; 409 (the lock wait timed out) would also be a correct refusal.
                assertThat(statuses.get(0)).as("round %d: one winner", round).isEqualTo(200);
                assertThat(statuses.get(1)).as("round %d: one loser", round).isIn(412, 409);
                MockHttpServletResponse winner = answers.stream().filter(a -> a.getStatus() == 200).findFirst()
                        .orElseThrow();
                etag = winner.getHeader("ETag");
                assertThat(etag).isEqualTo("\"" + round + "\"");
                assertThat(stored(point.id())).endsWith("/ACTIVE/" + round);
                assertThat(stored(point.id())).startsWith(JSON.readTree(winner.getContentAsString()).get("name")
                        .asString());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void editOfAnUnknownPointAnswers404() throws Exception {
        expectProblem(putPoint(UUID.randomUUID(), "\"0\"", edit(fixedBody("Nadie"), null), recruitment()), 404,
                "point-not-found");
    }

    @Test
    void editWhileTheRowIsLockedAnswers409ConcurrentChangeAndRepeatingItWorks() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));

        // Another transaction holds the row; the write waits for the 2 s lock timeout of the datasource, then the
        // transaction rolls back (nothing saved) and the API tells the client to repeat.
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (var lock = other.prepareStatement("SELECT id FROM donation_point WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, point.id());
                lock.executeQuery();
                expectProblem(putAsStaff(point, edit(fixedBody("Bloqueado"), null)), 409, "concurrent-change");
            } finally {
                other.rollback();
            }
        }

        assertThat(stored(point.id())).isEqualTo("Cruz Roja Quito/ACTIVE/0");
        putAsStaff(point, edit(fixedBody("Repetido"), null)).andExpect(status().isOk());
        assertThat(stored(point.id())).isEqualTo("Repetido/ACTIVE/1");
    }

    // --- edit: business rules ---------------------------------------------------------------------------------

    @Test
    void editOfAClosedPointAnswers422PointClosedAndRepeatingTheCloseIsIdempotent() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        putAsStaff(point, edit(fixedBody("Cruz Roja Quito"), "CLOSED")).andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""));

        // Editing (status absent or ACTIVE) is refused; closed is for good.
        expectProblem(putPoint(point.id(), "\"1\"", edit(fixedBody("Reabierto"), null), recruitment()), 422,
                "point-closed");
        expectProblem(putPoint(point.id(), "\"1\"", edit(fixedBody("Reabierto"), "ACTIVE"), recruitment()), 422,
                "point-closed");
        // Closing again changes nothing, whatever ETag is sent, and does not bump the version.
        putPoint(point.id(), "\"0\"", edit(fixedBody("Cruz Roja Quito"), "CLOSED"), recruitment())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(header().string("ETag", "\"1\""));
        putPoint(point.id(), "\"1\"", edit(fixedBody("Cruz Roja Quito"), "CLOSED"), recruitment())
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"1\""));

        assertThat(stored(point.id())).isEqualTo("Cruz Roja Quito/CLOSED/1");
    }

    @Test
    void editWithInvalidBusinessDataAnswers422AndKeepsTheStoredPoint() throws Exception {
        Created fixed = create(fixedBody("Cruz Roja Quito"));
        Created drive = create(driveBody("Campus UCE", TODAY, TODAY.plusDays(2)));

        // A fixed point cannot get a window; a drive cannot lose it.
        expectProblem(putAsStaff(fixed, edit(body("FIXED", "Cruz Roja Quito", TODAY, TODAY, afternoons()), null)),
                422, "invalid-point").andExpect(jsonPath("$.reason").value("a fixed point has no validity window"));
        expectProblem(putAsStaff(drive, edit(body("TEMPORARY", "Campus UCE", null, null, afternoons()), null)),
                422, "invalid-point").andExpect(jsonPath("$.reason").value("a temporary point needs a validity window"));

        assertThat(stored(fixed.id())).isEqualTo("Cruz Roja Quito/ACTIVE/0");
        assertThat(stored(drive.id())).isEqualTo("Campus UCE/ACTIVE/0");
    }

    @Test
    void editADriveToEndInThePastAnswers422ButAnExpiredDriveCanStillBeClosed() throws Exception {
        Created drive = create(driveBody("Campus UCE", TODAY, TODAY.plusDays(2)));

        expectProblem(putAsStaff(drive, edit(driveBody("Campus UCE", TODAY.minusDays(3), TODAY.minusDays(1)), null)),
                422, "invalid-point")
                .andExpect(jsonPath("$.reason").value("the validity end date must not be in the past"));
        assertThat(stored(drive.id())).isEqualTo("Campus UCE/ACTIVE/0");

        // Five days later the drive is over: it can no longer be edited, but staff can still close it.
        moveClockTo(NOW.plus(Duration.ofDays(5)));
        Map<String, Object> sameData = edit(driveBody("Campus UCE", TODAY, TODAY.plusDays(2)), null);
        expectProblem(putAsStaff(drive, sameData), 422, "invalid-point");
        putAsStaff(drive, edit(driveBody("Campus UCE", TODAY, TODAY.plusDays(2)), "CLOSED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(stored(drive.id())).isEqualTo("Campus UCE/CLOSED/1");
    }

    @Test
    void editWithAMissingFieldAnswers400NamingTheField() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        Map<String, Object> noAddress = edit(fixedBody("Cruz Roja Quito"), null);
        noAddress.remove("address");

        expectProblem(putAsStaff(point, noAddress), 400, "invalid-request")
                .andExpect(jsonPath("$.fields[0]").value("address"));
        assertThat(stored(point.id())).isEqualTo("Cruz Roja Quito/ACTIVE/0");
    }

    @Test
    void editKeepsTheSlotsThatAlreadyHaveBookingsAndAppliesTheNewCapacityToTheFreeOnes() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        // Two donors booked the first slot of today (appointments arrive with YAW-239; the row is what they change).
        jdbc.sql("UPDATE slot SET booked = 2 WHERE point_id = ? AND starts_at = ?::timestamptz")
                .params(point.id(), startsAt(TODAY, "14:00")).update();

        Map<String, Object> edited = fixedBody("Cruz Roja Quito");
        edited.put("schedules", daily("15:00", "16:00", 60, 6)); // 14:00 no longer produced, capacity 4 -> 6
        putAsStaff(point, edit(edited, null)).andExpect(status().isOk());

        // The booked 14:00 slot of today survives untouched (capacity 4, 2 free); the free 14:00 ones are gone.
        list(donor())
                .andExpect(jsonPath("$.items[0].freeSlots", hasSize(8)))
                .andExpect(jsonPath("$.items[0].freeSlots[0].startsAt").value(startsAt(TODAY, "14:00")))
                .andExpect(jsonPath("$.items[0].freeSlots[0].capacity").value(4))
                .andExpect(jsonPath("$.items[0].freeSlots[0].free").value(2))
                .andExpect(jsonPath("$.items[0].freeSlots[1].startsAt").value(startsAt(TODAY, "15:00")))
                .andExpect(jsonPath("$.items[0].freeSlots[1].capacity").value(6));
        assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE point_id = ? AND booked = 2").param(point.id())
                .query(Long.class).single()).isEqualTo(1);
    }
}

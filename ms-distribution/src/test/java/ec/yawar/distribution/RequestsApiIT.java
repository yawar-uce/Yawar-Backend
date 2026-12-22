package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.distribution.domain.Priority;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** The REST API of docs/openapi/ms-distribution.yaml: bodies, paging, ETag/If-Match, Idempotency-Key and problems. */
class RequestsApiIT extends AbstractDistributionIT {

    private static final String BODY =
            "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\",\"quantity\":2,\"priority\":\"EMERGENCY\"}";

    private ResultActions createWith(String key, String body) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/requests").with(hospital("quito-hcam"))
                .contentType(MediaType.APPLICATION_JSON).content(body);
        return mvc.perform(key == null ? request : request.header("Idempotency-Key", key));
    }

    private UUID reserved() {
        UUID request = create("quito-hcam", Priority.URGENT);
        deliver(unitsReserved(request, askReservation(request), 2));
        return request;
    }

    private String etag(UUID request) {
        return "\"" + version(request) + "\"";
    }

    @Test
    void create_answers202WithTheRequestOfTheHospitalOfTheToken() throws Exception {
        String location = createWith("key-12345678", BODY).andExpect(status().isAccepted())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.hospitalCode").value("quito-hcam"))
                .andExpect(jsonPath("$.bloodType").value("O_NEG"))
                .andExpect(jsonPath("$.component").value("RBC"))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.priority").value("EMERGENCY"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.pendingStep").value(nullValue()))
                .andExpect(jsonPath("$.attempts").value(0))
                .andExpect(jsonPath("$.units", hasSize(0)))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.createdAt").value(NOW.toString()))
                .andReturn().getResponse().getHeader("Location");

        assertThat(location).startsWith("/api/v1/requests/");
        mvc.perform(get(location).with(hospital("quito-hcam"))).andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""));
    }

    @Test
    void create_repeatedWithTheSameKeyReturnsTheSameRequest() throws Exception {
        JsonNode first = JSON.readTree(createWith("key-12345678", BODY).andReturn().getResponse().getContentAsString());

        createWith("key-12345678", BODY).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(first.path("id").asString()));
        expectProblem(createWith("key-12345678", BODY.replace("2", "3")), 422, "idempotency-key-reused");

        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void create_needsAUsableKey() throws Exception {
        expectProblem(createWith(null, BODY), 400, "idempotency-key-required");
        expectProblem(createWith(" ", BODY), 400, "idempotency-key-required");
        expectProblem(createWith("short", BODY), 400, "idempotency-key-invalid");
        expectProblem(createWith("with spaces inside", BODY), 400, "idempotency-key-invalid");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\",\"quantity\":0,\"priority\":\"URGENT\"}  | quantity",
            "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\",\"quantity\":51,\"priority\":\"URGENT\"} | quantity",
            "{\"component\":\"RBC\",\"quantity\":1,\"priority\":\"URGENT\"}                          | bloodType",
            "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\",\"quantity\":1}                          | priority"})
    void create_namesTheFieldThatIsWrong(String body, String field) throws Exception {
        expectProblem(createWith("key-12345678", body), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains(field)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{\"bloodType\":\"X\",\"component\":\"RBC\",\"quantity\":1,\"priority\":\"URGENT\"}"})
    void create_refusesAnUnreadableBody(String body) throws Exception {
        expectProblem(createWith("key-12345678", body), 400, "invalid-request");
    }

    private ResultActions createAsLogistics(String key, String hospitalMember) throws Exception {
        return mvc.perform(post("/api/v1/requests").with(logistics()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("{", "{" + hospitalMember)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"hospitalCode\":null,", "\"hospitalCode\":\"\",",
            "\"hospitalCode\":\"Quito-HCAM\",", "\"hospitalCode\":\"quito hcam\",", "\"hospitalCode\":\"-quito\",",
            "\"hospitalCode\":\"a1234567890123456789012345678901234567890123456789012345678901234\","})
    void logisticsMustNameAHospitalInTheFormatOfItsSite(String hospitalMember) throws Exception {
        expectProblem(createAsLogistics("key-12345678", hospitalMember), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("hospitalCode"))).andExpect(jsonPath("$.code").doesNotExist());
        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isZero();
    }

    /** By default only quito-hcam and guayaquil-htmc; quito-hee is a site of the staff, not a hospital. */
    @ParameterizedTest
    @ValueSource(strings = {"quito-hee", "quito-hcan", "nowhere"})
    void logisticsCanOnlyNameAKnownHospital(String code) throws Exception {
        expectProblem(createAsLogistics("key-12345678", "\"hospitalCode\":\"" + code + "\","), 400, "invalid-request")
                .andExpect(jsonPath("$.fields", contains("hospitalCode")))
                .andExpect(jsonPath("$.code").value("unknown-hospital"))
                .andExpect(jsonPath("$.detail").value("Ese hospital no está registrado. Revisa el código."));
        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isZero();
    }

    @Test
    void theListIsOnlyForWhatLogisticsTypes() throws Exception {
        mvc.perform(post("/api/v1/requests").with(hospital("loja-hma")).header("Idempotency-Key", "key-12345678")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.hospitalCode").value("loja-hma"));
    }

    @Test
    void theKeyOfLogisticsIsSeparateForEachHospital() throws Exception {
        String quito = "\"hospitalCode\":\"quito-hcam\",";
        JsonNode first = JSON.readTree(createAsLogistics("key-12345678", quito).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString());

        createAsLogistics("key-12345678", quito).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(first.path("id").asString()));
        createAsLogistics("key-12345678", "\"hospitalCode\":\"guayaquil-htmc\",").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.hospitalCode").value("guayaquil-htmc"));

        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aReservedRequestShowsItsUnitsAndUntilWhen() throws Exception {
        UUID request = reserved();

        mvc.perform(get("/api/v1/requests/" + request).with(logistics())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESERVED"))
                .andExpect(jsonPath("$.reservedUntil").value(NOW.plusSeconds(1800).toString()))
                .andExpect(jsonPath("$.reservationId").value(row(request).get("reservation_id").toString()))
                .andExpect(jsonPath("$.units", hasSize(2)))
                .andExpect(jsonPath("$.units[0].expiresAt").value(NOW.plusSeconds(5 * 86400).toString()))
                .andExpect(jsonPath("$.units[0].unitId").exists())
                .andExpect(jsonPath("$.units[0].bankId").exists());
    }

    /** The units are held for 1800 s; the mark is for less than five minutes. */
    @ParameterizedTest
    @CsvSource({"0, false", "1500, false", "1501, true", "1800, true", "1900, true"})
    void theTrayMarksTheReservationsAboutToExpire(long seconds, boolean marked) throws Exception {
        UUID request = reserved();
        moveClockTo(NOW.plusSeconds(seconds));

        mvc.perform(get("/api/v1/requests").with(logistics()))
                .andExpect(jsonPath("$.items[0].reservationExpiringSoon").value(marked));
        mvc.perform(get("/api/v1/requests/" + request).with(logistics()))
                .andExpect(jsonPath("$.reservationExpiringSoon").value(marked));
    }

    @Test
    void onlyAReservedRequestIsMarked() throws Exception {
        UUID request = reserved();
        moveClockTo(NOW.plusSeconds(1700));
        mvc.perform(post("/api/v1/requests/" + request + "/cancel").with(hospital("quito-hcam"))
                        .header("If-Match", etag(request))).andExpect(status().isOk())
                .andExpect(jsonPath("$.reservationExpiringSoon").value(false));
        createWith("key-12345678", BODY).andExpect(jsonPath("$.reservationExpiringSoon").value(false));
    }

    @Test
    void theTrayOfLogisticsIsOrderedByPriorityAndAge() throws Exception {
        UUID routine = create("quito-hcam", Priority.ROUTINE);
        moveClockTo(NOW.plusSeconds(1));
        UUID urgentOld = create("guayaquil-htmc", Priority.URGENT);
        moveClockTo(NOW.plusSeconds(2));
        UUID urgentNew = create("quito-hcam", Priority.URGENT);
        moveClockTo(NOW.plusSeconds(3));
        UUID emergency = create("guayaquil-htmc", Priority.EMERGENCY);

        mvc.perform(get("/api/v1/requests").with(logistics())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains(emergency.toString(), urgentOld.toString(),
                        urgentNew.toString(), routine.toString())))
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalItems").value(4)).andExpect(jsonPath("$.totalPages").value(1));
        mvc.perform(get("/api/v1/requests").with(logistics()).param("size", "3").param("page", "1"))
                .andExpect(jsonPath("$.items[*].id", contains(routine.toString())))
                .andExpect(jsonPath("$.totalItems").value(4)).andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(get("/api/v1/requests").with(logistics()).param("priority", "URGENT"))
                .andExpect(jsonPath("$.items[*].id", contains(urgentOld.toString(), urgentNew.toString())));
    }

    @Test
    void aHospitalListsItsOwnNewestFirstAndFiltersByStatus() throws Exception {
        UUID old = create("quito-hcam", Priority.EMERGENCY);
        moveClockTo(NOW.plusSeconds(1));
        create("guayaquil-htmc", Priority.EMERGENCY);
        moveClockTo(NOW.plusSeconds(2));
        UUID recent = create("quito-hcam", Priority.ROUTINE);
        moveClockTo(NOW.plusSeconds(3));
        UUID cancelled = create("quito-hcam", Priority.ROUTINE);
        mvc.perform(post("/api/v1/requests/" + cancelled + "/cancel").with(hospital("quito-hcam"))
                .header("If-Match", "\"0\"")).andExpect(status().isOk());

        mvc.perform(get("/api/v1/requests").with(hospital("quito-hcam"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id",
                        contains(cancelled.toString(), recent.toString(), old.toString())))
                .andExpect(jsonPath("$.totalItems").value(3));
        mvc.perform(get("/api/v1/requests").with(hospital("quito-hcam")).param("status", "PENDING"))
                .andExpect(jsonPath("$.items[*].id", contains(recent.toString(), old.toString())));
        mvc.perform(get("/api/v1/requests").with(hospital("quito-hcam"))
                        .param("status", "CANCELLED").param("status", "RESERVED"))
                .andExpect(jsonPath("$.items[*].id", contains(cancelled.toString())));
    }

    @ParameterizedTest
    @CsvSource({"size, 0", "size, 51", "page, -1", "status, LOST", "priority, NOW"})
    void aListParameterOutOfRangeIsNamed(String parameter, String value) throws Exception {
        expectProblem(mvc.perform(get("/api/v1/requests").with(logistics()).param(parameter, value)), 400,
                "invalid-request").andExpect(jsonPath("$.fields", contains(parameter)));
    }

    @Test
    void cancelDispatchAndDeliverAnswerTheNewVersion() throws Exception {
        UUID toCancel = reserved();
        mvc.perform(post("/api/v1/requests/" + toCancel + "/cancel").with(hospital("quito-hcam"))
                        .header("If-Match", etag(toCancel))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.statusReason").value("CANCELLED_BY_HOSPITAL"))
                .andExpect(jsonPath("$.units", hasSize(0)))
                .andExpect(header().string("ETag", "\"" + version(toCancel) + "\""));

        UUID request = reserved();
        UUID reservation = (UUID) row(request).get("reservation_id");
        mvc.perform(post("/api/v1/requests/" + request + "/dispatch").with(logistics())
                        .header("If-Match", etag(request))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RESERVED"))
                .andExpect(jsonPath("$.pendingStep").value("DISPATCH"))
                .andExpect(header().string("ETag", "\"" + version(request) + "\""));
        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        mvc.perform(post("/api/v1/requests/" + request + "/deliver").with(logistics())
                        .header("If-Match", etag(request))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("DISPATCHED"))
                .andExpect(jsonPath("$.pendingStep").value("DELIVER"));
        deliver(unitsEvent("inventory.units.delivered", request, reservation));
        mvc.perform(get("/api/v1/requests/" + request).with(logistics()))
                .andExpect(jsonPath("$.status").value("DELIVERED"));
    }

    @Test
    void aWriteNeedsTheCurrentVersion() throws Exception {
        UUID request = reserved();
        String path = "/api/v1/requests/" + request + "/dispatch";

        expectProblem(mvc.perform(post(path).with(logistics())), 428, "if-match-required");
        for (String value : new String[] {"\"0\"", "*", "W/" + etag(request), "2", etag(request) + ", \"9\""}) {
            expectProblem(mvc.perform(post(path).with(logistics()).header("If-Match", value)), 412, "stale-request");
        }
        assertThat(outbox("inventory.dispatch")).isEmpty();
    }

    @Test
    void whatTheStatusDoesNotAllowIsAConflictThatSaysWhy() throws Exception {
        UUID pending = create("quito-hcam", Priority.URGENT);
        expectProblem(mvc.perform(post("/api/v1/requests/" + pending + "/dispatch").with(logistics())
                .header("If-Match", etag(pending))), 409, "invalid-request-transition")
                .andExpect(jsonPath("$.from").value("PENDING")).andExpect(jsonPath("$.to").value("DISPATCHED"));

        UUID leaving = reserved();
        requests.dispatch(leaving, version(leaving));
        expectProblem(mvc.perform(post("/api/v1/requests/" + leaving + "/cancel").with(hospital("quito-hcam"))
                .header("If-Match", etag(leaving))), 409, "saga-step-in-progress")
                .andExpect(jsonPath("$.pendingStep").value("DISPATCH"));
    }

    @Test
    void theHistoryIsTheTimelineOldestFirst() throws Exception {
        UUID request = reserved();

        mvc.perform(get("/api/v1/requests/" + request + "/history").with(hospital("quito-hcam")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(request.toString()))
                .andExpect(jsonPath("$.items[*].to", contains("PENDING", "RESERVED")))
                .andExpect(jsonPath("$.items[0].from").value(nullValue()))
                .andExpect(jsonPath("$.items[1].from").value("PENDING"))
                .andExpect(jsonPath("$.items[1].actor").value("system"))
                .andExpect(jsonPath("$.items[1].at").value(NOW.toString()))
                .andExpect(jsonPath("$.size").value(50)).andExpect(jsonPath("$.totalItems").value(2));
        mvc.perform(get("/api/v1/requests/" + request + "/history").with(logistics()).param("size", "1")
                        .param("page", "1")).andExpect(jsonPath("$.items[*].to", contains("RESERVED")))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    @Test
    void theHistoryNamesThePersonWhoActed() throws Exception {
        String nurse = UUID.randomUUID().toString();
        String location = mvc.perform(post("/api/v1/requests").with(hospital("quito-hcam", nurse))
                .contentType(MediaType.APPLICATION_JSON).content(BODY).header("Idempotency-Key", "key-12345678"))
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location + "/history").with(logistics())).andExpect(jsonPath("$.items[0].actor").value(nurse));
    }

    @Test
    void anUnknownRequestAndAMalformedIdAreDifferentProblems() throws Exception {
        for (String suffix : new String[] {"", "/history"}) {
            expectProblem(mvc.perform(get("/api/v1/requests/" + UUID.randomUUID() + suffix).with(logistics())), 404,
                    "request-not-found");
            expectProblem(mvc.perform(get("/api/v1/requests/not-a-uuid" + suffix).with(logistics())), 400,
                    "invalid-request").andExpect(jsonPath("$.fields", contains("id")));
        }
    }
}

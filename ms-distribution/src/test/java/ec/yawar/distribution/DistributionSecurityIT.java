package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.distribution.domain.Priority;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Who may call what, with the real realm roles, and the wall between hospitals: the hospital of a user is the claim
 * {@code site} of the token and nothing else.
 */
class DistributionSecurityIT extends AbstractDistributionIT {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> READERS = Set.of("hospital", "logistics", "administrator", "auditor");
    private static final String BODY =
            "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\",\"quantity\":1,\"priority\":\"URGENT\"}";

    /** Every token has a site: the staff of Yawar carry one too, and for them it must not matter. */
    private void assertOnly(Set<String> allowed, int answer, Supplier<MockHttpServletRequestBuilder> request)
            throws Exception {
        for (String role : ALL_ROLES) {
            int status = mvc.perform(request.get().with(role(role, "quito-hcam"))).andReturn().getResponse()
                    .getStatus();
            assertThat(status).as("role %s", role).isEqualTo(allowed.contains(role) ? answer : 403);
        }
        mvc.perform(request.get()).andExpect(status().isUnauthorized());
    }

    private static MockHttpServletRequestBuilder creation() {
        return post("/api/v1/requests").contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private static MockHttpServletRequestBuilder creationFor(String hospital) {
        return creation().content(BODY.replace("{", "{\"hospitalCode\":\"" + hospital + "\","));
    }

    private long stored() {
        return jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single();
    }

    private UUID reserved(String hospital) {
        UUID request = create(hospital, Priority.URGENT);
        deliver(unitsReserved(request, askReservation(request), 2));
        return request;
    }

    @Test
    void readingIsForTheHospitalAndTheStaff() throws Exception {
        UUID request = create("quito-hcam", Priority.URGENT);

        assertOnly(READERS, 200, () -> get("/api/v1/requests"));
        assertOnly(READERS, 200, () -> get("/api/v1/requests/" + request));
        assertOnly(READERS, 200, () -> get("/api/v1/requests/" + request + "/history"));
    }

    @Test
    void theHospitalAndLogisticsCreateAndOnlyTheHospitalCancels() throws Exception {
        assertOnly(Set.of("hospital", "logistics"), 202, () -> creationFor("quito-hcam"));

        UUID request = create("quito-hcam", Priority.URGENT);
        assertOnly(Set.of("hospital"), 200,
                () -> post("/api/v1/requests/" + request + "/cancel").header("If-Match", "\"0\""));
        assertThat(version(request)).as("exactly one write went through").isEqualTo(1);
    }

    @Test
    void onlyLogisticsDispatchesAndConfirmsTheDelivery() throws Exception {
        UUID request = reserved("quito-hcam");
        String etag = "\"" + version(request) + "\"";
        assertOnly(Set.of("logistics"), 202,
                () -> post("/api/v1/requests/" + request + "/dispatch").header("If-Match", etag));

        deliver(unitsEvent("inventory.dispatch.confirmed", request, (UUID) row(request).get("reservation_id")));
        String dispatched = "\"" + version(request) + "\"";
        assertOnly(Set.of("logistics"), 202,
                () -> post("/api/v1/requests/" + request + "/deliver").header("If-Match", dispatched));
    }

    @Test
    void oneHospitalNeitherSeesNorChangesTheRequestsOfAnother() throws Exception {
        UUID quito = reserved("quito-hcam");
        UUID guayaquil = create("guayaquil-htmc", Priority.ROUTINE);
        String etag = "\"" + version(quito) + "\"";

        for (String path : List.of("/api/v1/requests/" + quito, "/api/v1/requests/" + quito + "/history")) {
            expectProblem(mvc.perform(get(path).with(hospital("guayaquil-htmc"))), 404, "request-not-found");
            mvc.perform(get(path).with(hospital("quito-hcam"))).andExpect(status().isOk());
        }
        // With the right version, so that only the hospital is wrong.
        expectProblem(mvc.perform(post("/api/v1/requests/" + quito + "/cancel").with(hospital("guayaquil-htmc"))
                .header("If-Match", etag)), 404, "request-not-found");
        mvc.perform(post("/api/v1/requests/" + quito + "/dispatch").with(hospital("quito-hcam"))
                .header("If-Match", etag)).andExpect(status().isForbidden());
        assertThat(statusOf(quito)).isEqualTo("RESERVED");
        assertThat(outbox("inventory.release")).isEmpty();

        mvc.perform(get("/api/v1/requests").with(hospital("quito-hcam")))
                .andExpect(jsonPath("$.items[*].id", contains(quito.toString())))
                .andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get("/api/v1/requests").with(hospital("guayaquil-htmc")))
                .andExpect(jsonPath("$.items[*].id", contains(guayaquil.toString())));
    }

    @Test
    void aHospitalCannotChooseAnotherHospitalInTheBodyOrTheQuery() throws Exception {
        create("guayaquil-htmc", Priority.ROUTINE);

        expectProblem(mvc.perform(creationFor("guayaquil-htmc").with(hospital("quito-hcam"))), 403,
                "hospital-not-allowed");
        assertThat(stored()).as("nothing was registered").isEqualTo(1);
        mvc.perform(creationFor("quito-hcam").with(hospital("quito-hcam"))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.hospitalCode").value("quito-hcam"));
        mvc.perform(get("/api/v1/requests").with(hospital("quito-hcam")).param("hospitalCode", "guayaquil-htmc"))
                .andExpect(jsonPath("$.items[*].hospitalCode", contains("quito-hcam")));
    }

    /** Seeing every request is not the same as asking in the name of every hospital. */
    @ParameterizedTest
    @ValueSource(strings = {"administrator", "auditor"})
    void aHospitalWithAReadingRoleCannotChooseEither(String reader) throws Exception {
        expectProblem(mvc.perform(creationFor("guayaquil-htmc").with(jwt().jwt(j -> j.claim("site", "quito-hcam"))
                .authorities(new SimpleGrantedAuthority("ROLE_hospital"),
                        new SimpleGrantedAuthority("ROLE_" + reader)))), 403, "hospital-not-allowed");
        assertThat(stored()).isZero();
    }

    @Test
    void whatLogisticsRegistersBelongsToThatHospitalAndTheHistorySaysWhoDidIt() throws Exception {
        String operator = UUID.randomUUID().toString();
        // The site of the operator is another one and does not matter.
        String location = mvc.perform(creationFor("guayaquil-htmc").with(jwt()
                        .jwt(j -> j.subject(operator).claim("site", "quito-hcam"))
                        .authorities(new SimpleGrantedAuthority("ROLE_logistics"))))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.hospitalCode").value("guayaquil-htmc"))
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location + "/history").with(hospital("guayaquil-htmc"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].to").value("PENDING"))
                .andExpect(jsonPath("$.items[0].actor").value(operator));
        expectProblem(mvc.perform(get(location).with(hospital("quito-hcam"))), 404, "request-not-found");
        mvc.perform(post(location + "/cancel").with(hospital("guayaquil-htmc")).header("If-Match", "\"0\""))
                .andExpect(status().isOk());
    }

    @Test
    void aHospitalWithoutSiteGetsItsOwnProblemEverywhere() throws Exception {
        UUID request = create("quito-hcam", Priority.URGENT);
        for (MockHttpServletRequestBuilder call : List.of(creation(), get("/api/v1/requests"),
                get("/api/v1/requests/" + request), get("/api/v1/requests/" + request + "/history"),
                post("/api/v1/requests/" + request + "/cancel").header("If-Match", "\"0\""))) {
            expectProblem(mvc.perform(call.with(role("hospital"))), 403, "hospital-site-missing");
        }
        assertThat(jdbc.sql("SELECT count(*) FROM distribution_request").query(Long.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Quito-HCAM", "quito hcam", "quito_hcam", "-quito"})
    void aSiteInAnotherFormatIsNotCorrected(String site) throws Exception {
        expectProblem(mvc.perform(creation().with(hospital(site))), 403, "hospital-site-invalid");
    }

    @Test
    void theSiteOfTheStaffIsNotUsed() throws Exception {
        create("quito-hcam", Priority.URGENT);
        create("guayaquil-htmc", Priority.URGENT);

        for (String role : List.of("logistics", "administrator", "auditor")) {
            mvc.perform(get("/api/v1/requests").with(role(role, "quito-hcam")))
                    .andExpect(jsonPath("$.totalItems").value(2));
            mvc.perform(get("/api/v1/requests").with(role(role))).andExpect(status().isOk());
        }
    }

    @Test
    void whatIsNotListedIsDeniedForEveryone() throws Exception {
        UUID request = create("quito-hcam", Priority.URGENT);
        for (String role : ALL_ROLES) {
            for (MockHttpServletRequestBuilder call : List.of(delete("/api/v1/requests/" + request),
                    put("/api/v1/requests/" + request), post("/api/v1/requests/" + request + "/history"),
                    get("/api/v1/sagas"))) {
                mvc.perform(call.with(role(role, "quito-hcam"))).andExpect(status().isForbidden());
            }
        }
    }
}

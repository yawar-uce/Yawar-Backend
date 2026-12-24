package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.traceability.domain.chain.Story;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** {@code GET /units} and {@code GET /units/{id}}: who may read them, what they answer and what logistics never sees. */
class UnitsApiIT extends ApiIT {

    private final Story story = new Story();
    private final UUID request = UUID.randomUUID();
    private final UUID reservation = UUID.randomUUID();
    private final UUID excursion = UUID.randomUUID();

    @BeforeEach
    void aDeliveredUnitAndAnotherOfTheSameReservation() {
        emptyTheLedger();
        record(story.donated().registered().requested(request, "quito-hcam").available()
                .excursion(excursion, story.fridge, false).reserved(reservation, request)
                .dispatched(reservation, request).delivered(reservation, request));
    }

    // --- roles ----------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"logistics,200", "auditor,200", "administrator,200", "donor,403", "recruitment,403", "hospital,403",
            "agent,403"})
    void eachRole(String role, int status) throws Exception {
        assertThat(call("/units", role).getStatus()).isEqualTo(status);
        assertThat(call("/units/" + story.unit, role).getStatus()).isEqualTo(status);
    }

    @Test
    void withoutATokenNothingIsAnswered() throws Exception {
        assertThat(call("/units").getStatus()).isEqualTo(401);
        assertThat(call("/units/" + story.unit).getStatus()).isEqualTo(401);
    }

    // --- the donor ------------------------------------------------------------------------------------------------

    @Test
    void logisticsNeverGetsTheDonor() throws Exception {
        String list = call("/units", "logistics").getContentAsString();
        String detail = call("/units/" + story.unit, "logistics").getContentAsString();

        assertThat(list).contains(story.unit.toString()).doesNotContain("donorId", story.donor.toString());
        assertThat(detail).contains(story.donation.toString()).doesNotContain("donorId", story.donor.toString());
        JsonNode problem = problem(403, "donor-filter-not-allowed", "/units?donorId=" + story.donor, "logistics");
        assertThat(problem.path("detail").asString())
                .isEqualTo("Solo auditoría y administración pueden buscar por donante.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"auditor", "administrator"})
    void theAuditorAndTheAdministratorGetTheDonorAlsoWhenItIsNotKnown(String role) throws Exception {
        JsonNode byDonor = json("/units?donorId=" + story.donor, role);

        assertThat(byDonor.path("totalItems").asInt()).isEqualTo(1);
        assertThat(byDonor.at("/items/0/donorId").asString()).isEqualTo(story.donor.toString());
        assertThat(json("/units/" + story.unit, role).at("/donation/donorId").asString())
                .isEqualTo(story.donor.toString());
        JsonNode unknown = json("/units?unitId=" + story.other, role).at("/items/0");
        assertThat(unknown.has("donorId")).isTrue();
        assertThat(unknown.path("donorId").isNull()).isTrue();
    }

    @Test
    void severalRolesGiveTheWidestAnswer() throws Exception {
        assertThat(json("/units?donorId=" + story.donor, "logistics", "auditor").at("/items/0/donorId").asString())
                .isEqualTo(story.donor.toString());
    }

    // --- search ---------------------------------------------------------------------------------------------------

    @Test
    void aSummaryHasWhatTheContractSays() throws Exception {
        JsonNode item = json("/units?unitId=" + story.unit, "auditor").at("/items/0");

        assertThat(item.path("unitId").asString()).isEqualTo(story.unit.toString());
        assertThat(item.path("donationId").asString()).isEqualTo(story.donation.toString());
        assertThat(item.path("component").asString()).isEqualTo("RBC");
        assertThat(item.path("bloodType").asString()).isEqualTo("O_NEG");
        assertThat(item.path("state").asString()).isEqualTo("DELIVERED");
        assertThat(item.path("stateReason").isNull()).isTrue();
        assertThat(item.path("hospitalCode").asString()).isEqualTo("quito-hcam");
        assertThat(item.path("requestId").asString()).isEqualTo(request.toString());
        assertThat(item.path("complete").asBoolean()).isTrue();
        assertThat(item.path("missingLinks").isArray()).isTrue();
        assertThat(item.path("missingLinks")).isEmpty();
        assertThat(item.path("lastEventAt").asString()).isEqualTo(story.at("inventory.units.delivered").toString());
    }

    @Test
    void theFiltersCombineAndAnUnknownIdGivesAnEmptyPage() throws Exception {
        assertThat(ids(json("/units?requestId=" + request, "logistics")))
                .containsExactlyInAnyOrder(story.unit, story.other);
        assertThat(ids(json("/units?requestId=" + request + "&donationId=" + story.donation, "logistics")))
                .containsExactly(story.unit);
        JsonNode none = json("/units?unitId=" + UUID.randomUUID(), "logistics");
        assertThat(none.path("items")).isEmpty();
        assertThat(none.path("totalItems").asInt()).isZero();
        assertThat(none.path("totalPages").asInt()).isZero();
    }

    @Test
    void aUnitThatWasReleasedIsStillFoundByThatRequest() throws Exception {
        Story released = new Story();
        UUID other = UUID.randomUUID();
        UUID former = UUID.randomUUID();
        record(released.registered().available().requested(other, "quito-hcam").reserved(former, other)
                .released(former, other, "EXPIRED", released.unit, released.other));

        JsonNode page = json("/units?requestId=" + other + "&unitId=" + released.unit, "logistics");

        assertThat(ids(page)).containsExactly(released.unit);
        assertThat(page.at("/items/0/hospitalCode").isNull()).isTrue();
        assertThat(page.at("/items/0/requestId").isNull()).isTrue();
        assertThat(page.at("/items/0/complete").asBoolean()).isFalse();
        assertThat(page.at("/items/0/missingLinks/0").asString()).isEqualTo("DONATION");
    }

    @Test
    void theUnitWithTheLatestEventComesFirstAndThePagesAreStable() throws Exception {
        Story later = new Story().skipMinutes(600);
        record(later.registered());

        JsonNode first = json("/units?size=2", "logistics");
        JsonNode second = json("/units?size=2&page=1", "logistics");

        assertThat(first.path("page").asInt()).isZero();
        assertThat(first.path("size").asInt()).isEqualTo(2);
        assertThat(first.path("totalItems").asInt()).isEqualTo(3);
        assertThat(first.path("totalPages").asInt()).isEqualTo(2);
        assertThat(ids(first).getFirst()).isEqualTo(later.unit);
        assertThat(ids(first)).doesNotContainAnyElementsOf(ids(second));
        assertThat(ids(second)).hasSize(1);
    }

    // --- detail ---------------------------------------------------------------------------------------------------

    @Test
    void theDetailHasTheWholeChain() throws Exception {
        JsonNode chain = json("/units/" + story.unit, "auditor");

        assertThat(chain.path("state").asString()).isEqualTo("DELIVERED");
        assertThat(chain.path("bankId").asString()).isEqualTo(story.bank.toString());
        assertThat(chain.path("fridgeId").asString()).isEqualTo(story.fridge.toString());
        assertThat(chain.path("collectedAt").asString()).isEqualTo("2026-12-18T14:00:00Z");
        assertThat(chain.path("complete").asBoolean()).isTrue();
        assertThat(chain.at("/donation/donatedAt").asString()).isEqualTo("2026-12-18T14:00:00Z");
        assertThat(chain.at("/excursions/0/excursionId").asString()).isEqualTo(excursion.toString());
        assertThat(chain.at("/excursions/0/fridgeLabel").asString()).isEqualTo("Refrigerador 1");
        assertThat(chain.at("/excursions/0/minTemperature").asDouble()).isEqualTo(6.2);
        assertThat(chain.at("/excursions/0/affectedUnit").asBoolean()).isFalse();
        assertThat(chain.at("/reservations/0/status").asString()).isEqualTo("DELIVERED");
        assertThat(chain.at("/reservations/0/releasedAt").isNull()).isTrue();
        assertThat(chain.at("/destination/hospitalCode").asString()).isEqualTo("quito-hcam");
        assertThat(chain.path("timeline")).hasSize(story.events.size());
        assertThat(chain.at("/timeline/0/position").asInt()).isEqualTo(1);
        assertThat(chain.at("/timeline/0/eventType").asString()).isEqualTo("appointments.donation.recorded");
        assertThat(chain.at("/timeline/0/producer").asString()).isEqualTo("ms-appointments");
    }

    @Test
    void anIncompleteChainSaysWhatIsMissing() throws Exception {
        JsonNode chain = json("/units/" + story.other, "logistics");

        assertThat(chain.path("complete").asBoolean()).isFalse();
        assertThat(chain.path("missingLinks").valueStream().map(JsonNode::asString).toList())
                .isEqualTo(List.of("DONATION", "REGISTRATION"));
        assertThat(chain.path("donation").isNull()).isTrue();
    }

    // --- refusals -------------------------------------------------------------------------------------------------

    @Test
    void aUnitThatNobodyNamesIsNotFound() throws Exception {
        assertThat(problem(404, "unit-not-found", "/units/" + UUID.randomUUID(), "auditor").path("detail").asString())
                .isEqualTo("No hay ningún registro de esa unidad.");
    }

    @ParameterizedTest
    @CsvSource({"/units?size=51,size", "/units?size=0,size", "/units?page=-1,page", "/units?page=x,page",
            "/units?unitId=1,unitId", "/units?donorId=1,donorId", "/units/not-an-id,id"})
    void aBadParameterIsNamed(String path, String field) throws Exception {
        JsonNode problem = problem(400, "invalid-request", path, "auditor");

        assertThat(problem.path("fields").valueStream().map(JsonNode::asString).toList()).containsExactly(field);
    }

    private static List<UUID> ids(JsonNode page) {
        return page.path("items").valueStream().map(item -> UUID.fromString(item.path("unitId").asString())).toList();
    }
}

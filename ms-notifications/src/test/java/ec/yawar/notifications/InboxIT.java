package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import tools.jackson.databind.JsonNode;

/** The inbox of each caller: a donor, the staff of one hospital, or everyone with a role. */
class InboxIT extends ApiIT {

    private static final String UNREAD = BASE + "/unread-count";
    private static final String READ_ALL = BASE + "/read-all";

    private final String site = "hospital-" + UUID.randomUUID();

    @Test
    void theDonorSeesTheirMessagesTheNewestFirst() throws Exception {
        Donor donor = donor();
        UUID old = message("donor:" + donor.id(), "2027-01-01T10:00:00Z");
        UUID recent = message("donor:" + donor.id(), "2027-01-02T10:00:00Z");
        message("donor:" + donor().id(), "2027-01-03T10:00:00Z");

        JsonNode page = json(200, get(BASE), donor.token());

        assertThat(ids(page)).containsExactly(recent, old);
        assertThat(page.path("totalItems").asLong()).isEqualTo(2);
        assertThat(page.path("totalPages").asInt()).isEqualTo(1);
        JsonNode first = page.at("/items/0");
        assertThat(first.path("kind").asString()).isEqualTo("APPOINTMENT_BOOKED");
        assertThat(first.path("title").asString()).isEqualTo("Título");
        assertThat(first.path("body").asString()).isEqualTo("Texto");
        assertThat(first.path("link").asString()).isEqualTo("/donor/appointments");
        assertThat(first.path("createdAt").asString()).isEqualTo("2027-01-02T10:00:00Z");
        assertThat(first.has("readAt")).isTrue();
        assertThat(first.path("readAt").isNull()).isTrue();
    }

    @Test
    void messagesOfTheSameMomentKeepTheirOrderAcrossPages() throws Exception {
        Donor donor = donor();
        for (int i = 0; i < 5; i++) {
            message("donor:" + donor.id(), "2027-01-01T10:00:00Z");
        }

        List<UUID> all = ids(json(200, get(BASE), donor.token()));
        JsonNode second = json(200, get(BASE).param("size", "2").param("page", "1"), donor.token());

        assertThat(ids(second)).isEqualTo(all.subList(2, 4));
        assertThat(second.path("totalPages").asInt()).isEqualTo(3);
        assertThat(json(200, get(BASE).param("page", "9"), donor.token()).path("items")).isEmpty();
    }

    @Test
    void readingIsOfEachPersonAndTheFirstTimeIsKept() throws Exception {
        JwtRequestPostProcessor one = hospital(site);
        JwtRequestPostProcessor other = hospital(site);
        UUID message = message("hospital:" + site, "2027-01-01T10:00:00Z");
        message("hospital:" + site, "2027-01-02T10:00:00Z");
        assertThat(unread(one)).isEqualTo(2);

        assertThat(call(post(BASE + "/" + message + "/read"), one).getStatus()).isEqualTo(204);
        String first = readAt(message);
        assertThat(call(post(BASE + "/" + message + "/read"), one).getStatus()).isEqualTo(204);

        assertThat(readAt(message)).isEqualTo(first);
        assertThat(unread(one)).isEqualTo(1);
        assertThat(unread(other)).isEqualTo(2);
        assertThat(ids(json(200, get(BASE).param("unread", "true"), one))).hasSize(1).doesNotContain(message);
        assertThat(json(200, get(BASE), one).at("/items/1/readAt").asString()).isNotBlank();
    }

    @Test
    void everythingIsReadAtOnce() throws Exception {
        Donor donor = donor();
        Donor other = donor();
        message("donor:" + donor.id(), "2027-01-01T10:00:00Z");
        message("donor:" + donor.id(), "2027-01-02T10:00:00Z");
        message("donor:" + other.id(), "2027-01-02T10:00:00Z");

        assertThat(call(post(READ_ALL), donor.token()).getStatus()).isEqualTo(204);
        assertThat(call(post(READ_ALL), donor.token()).getStatus()).isEqualTo(204);

        assertThat(unread(donor.token())).isZero();
        assertThat(unread(other.token())).isEqualTo(1);
    }

    /** What is not of the caller does not exist for them. */
    @Test
    void anotherHospitalOrDonorCannotReadIt() throws Exception {
        UUID ofHospital = message("hospital:" + site, "2027-01-01T10:00:00Z");
        UUID ofDonor = message("donor:" + donor().id(), "2027-01-01T10:00:00Z");

        for (UUID id : List.of(ofHospital, ofDonor, UUID.randomUUID())) {
            for (JwtRequestPostProcessor user : List.of(hospital("another"), donor().token(), as("administrator"))) {
                assertThat(problem(404, "notification-not-found", post(BASE + "/" + id + "/read"), user)
                        .path("detail").asString()).isEqualTo("No encontramos ese mensaje en tu bandeja.");
            }
        }
        assertThat(json(200, get(BASE), hospital("another-" + site)).path("items")).isEmpty();
    }

    @Test
    void theStaffSeesTheMessagesOfTheirRoles() throws Exception {
        UUID stock = message("role:logistics,role:administrator", "2027-01-01T10:00:00Z");
        UUID failed = message("hospital:" + site + ",role:logistics", "2027-01-02T10:00:00Z");

        assertThat(ids(json(200, get(BASE).param("size", "50"), as("logistics")))).contains(stock, failed);
        assertThat(ids(json(200, get(BASE).param("size", "50"), as("administrator")))).contains(stock)
                .doesNotContain(failed);
        assertThat(ids(json(200, get(BASE).param("size", "50"), as("logistics", "administrator")))).as("only once")
                .containsOnlyOnce(stock);
        assertThat(ids(json(200, get(BASE), hospital(site)))).containsExactly(failed);
        assertThat(ids(json(200, get(BASE).param("size", "50"), as("auditor")))).doesNotContain(stock, failed);
    }

    @Test
    void aHospitalUserNeedsAUsableSite() throws Exception {
        for (var request : List.of(get(BASE), get(UNREAD), post(READ_ALL), post(BASE + "/" + UUID.randomUUID() + "/read"))) {
            assertThat(problem(403, "hospital-site-missing", request, as("hospital")).path("detail").asString())
                    .isEqualTo("Tu cuenta no tiene un hospital asignado. Pide al administrador que registre tu sede.");
        }
        assertThat(problem(403, "hospital-site-invalid", get(BASE), hospital("Quito HCAM")).path("detail").asString())
                .isEqualTo("La sede de tu cuenta no tiene un formato válido. Pide al administrador que la corrija.");
        problem(403, "hospital-site-missing", get(BASE), hospital(" "));
    }

    @Test
    void aDonorThatIsNotKnownYetHasAnEmptyInbox() throws Exception {
        Donor unknown = unknownDonor();

        assertThat(json(200, get(BASE), unknown.token()).path("totalItems").asLong()).isZero();
        assertThat(unread(unknown.token())).isZero();
        assertThat(call(post(READ_ALL), unknown.token()).getStatus()).isEqualTo(204);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?page=-1", "?page=10001", "?size=0", "?size=51", "?size=x", "?unread=maybe"})
    void aWrongParameterIsNamed(String query) throws Exception {
        JsonNode problem = problem(400, "invalid-request", get(BASE + query), donor().token());

        assertThat(problem.at("/fields/0").asString()).isEqualTo(query.substring(1, query.indexOf('=')));
    }

    @Test
    void anIdThatIsNotOneIsRefused() throws Exception {
        problem(400, "invalid-request", post(BASE + "/abc/read"), donor().token());
    }

    @Test
    void withoutATokenOrARoleThereIsNoInbox() throws Exception {
        assertThat(call(get(BASE), null).getStatus()).isEqualTo(401);
        assertThat(call(get(BASE), as("agent")).getStatus()).isEqualTo(403);
        assertThat(call(get(BASE), donor().token()).getHeader("Cache-Control")).contains("no-store");
    }

    private UUID message(String audiences, String createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO notification (id, source, kind, audiences, title, body, link, created_at)
                VALUES (:id, :source, 'APPOINTMENT_BOOKED', string_to_array(:audiences, ','), 'Título', 'Texto',
                        '/donor/appointments', CAST(:at AS timestamptz))""")
                .param("id", id).param("source", id.toString()).param("audiences", audiences).param("at", createdAt)
                .update();
        return id;
    }

    private String readAt(UUID message) {
        return jdbc.sql("SELECT read_at FROM notification_read WHERE notification_id = ?").param(message)
                .query(Instant.class).single().toString();
    }

    private long unread(JwtRequestPostProcessor user) throws Exception {
        return json(200, get(UNREAD), user).path("unread").asLong();
    }

    private static List<UUID> ids(JsonNode page) {
        return page.path("items").valueStream().map(i -> UUID.fromString(i.path("id").asString())).toList();
    }

    private static JwtRequestPostProcessor hospital(String site) {
        String user = UUID.randomUUID().toString();
        return jwt().jwt(j -> j.subject(user).claim("site", site))
                .authorities(new SimpleGrantedAuthority("ROLE_hospital"));
    }
}

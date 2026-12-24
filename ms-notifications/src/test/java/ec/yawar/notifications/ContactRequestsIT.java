package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.application.request.RetainedContacts;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** An administrator asks a donor to contact the blood bank (YAW-397): always the same text, and never why. */
class ContactRequestsIT extends ApiIT {

    static final String REQUESTS = BASE + "/contact-requests";

    @Autowired Sender sender;
    @Autowired RetainedContacts retained;

    private final JwtRequestPostProcessor admin = administrator("admin-" + UUID.randomUUID());

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
    }

    @Test
    void theDonorIsAskedByTheirChannelAndTheInboxWithTheFixedText() throws Exception {
        Donor donor = withEmail();

        JsonNode created = json(201, ask(donor.id(), key()), admin);

        assertThat(created.propertyNames()).containsExactlyInAnyOrder("id", "donorId", "requestedBy", "requestedAt",
                "status");
        assertThat(created.path("donorId").asString()).isEqualTo(donor.id().toString());
        assertThat(created.path("requestedBy").asString()).startsWith("admin-");
        assertThat(created.path("status").asString()).isEqualTo("PENDING");
        JsonNode message = json(200, get(BASE), donor.token()).at("/items/0");
        assertThat(message.path("kind").asString()).isEqualTo("CONTACT_BLOOD_BANK");
        assertThat(message.path("title").asString()).isEqualTo("Comunícate con el banco de sangre");
        assertThat(message.path("body").asString()).isEqualTo("Te pedimos que te comuniques con el banco de sangre. "
                + "Banco de Sangre de prueba, 02 000 0000, banco@example.com");
        assertThat(message.path("link").isNull()).isTrue();

        sender.run();
        JsonNode page = json(200, list(donor.id()), admin);
        assertThat(page.at("/items/0/status").asString()).isEqualTo("SENT");
        assertThat(page.path("reachability").asString()).isEqualTo("REACHABLE");
    }

    /** It is not a campaign: who refused those is asked too. */
    @Test
    void itDoesNotDependOnTheConsentOfCommunications() throws Exception {
        Donor donor = withEmail();
        donors.change(donor.id(), r -> r.withCommunications(false, 1));
        json(201, ask(donor.id(), key()), admin);

        sender.run();

        assertThat(json(200, list(donor.id()), admin).at("/items/0/status").asString()).isEqualTo("SENT");
    }

    @Test
    void withoutAnAddressItIsOnlyInTheApp() throws Exception {
        Donor donor = donor();

        assertThat(json(201, ask(donor.id(), key()), admin).path("status").asString()).isEqualTo("IN_APP_ONLY");
        assertThat(json(200, list(donor.id()), admin).path("reachability").asString()).isEqualTo("IN_APP_ONLY");
    }

    @Test
    void aRepeatReturnsTheSameAndSendsNothing() throws Exception {
        Donor donor = withEmail();
        String key = key();
        JsonNode first = json(201, ask(donor.id(), key), admin);

        assertThat(json(201, ask(donor.id(), key), admin)).isEqualTo(first);
        assertThat(messages(donor.id())).isEqualTo(1);
        problem(422, "idempotency-key-reused", ask(donor().id(), key), admin);
        assertThat(json(201, ask(donor.id(), key), administrator("another")).path("id"))
                .as("the key is of who asks").isNotEqualTo(first.path("id"));
    }

    @Test
    void theSameKeyAtOnceAsksOnce() throws Exception {
        Donor donor = withEmail();
        String key = key();
        List<Callable<String>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> json(201, ask(donor.id(), key), admin).path("id").asString());
        }
        List<String> ids = new ArrayList<>();
        try (var threads = Executors.newFixedThreadPool(8)) {
            for (Future<String> call : threads.invokeAll(calls)) {
                ids.add(call.get());
            }
        }
        assertThat(ids).hasSize(8).containsOnly(ids.getFirst());
        assertThat(messages(donor.id())).isEqualTo(1);
    }

    @Test
    void whoIsNotKnownAndWhoLeftCannotBeAsked() throws Exception {
        UUID nobody = UUID.randomUUID();
        problem(404, "donor-not-found", ask(nobody, key()), admin);
        assertThat(json(200, list(nobody), admin).path("reachability").asString()).isEqualTo("UNKNOWN");
        assertThat(jdbc.sql("SELECT count(*) FROM recipient WHERE donor_id = ?").param(nobody).query(Long.class)
                .single()).as("asking leaves nothing behind").isZero();

        Donor gone = withEmail();
        json(201, ask(gone.id(), key()), admin);
        donors.change(gone.id(), Recipient::erase);
        problem(409, "donor-not-reachable", ask(gone.id(), key()), admin);
        JsonNode page = json(200, list(gone.id()), admin);
        assertThat(page.path("reachability").asString()).isEqualTo("UNREACHABLE");
        assertThat(page.at("/items/0/status").asString()).as("it was never sent").isEqualTo("FAILED");
    }

    /** As it is delivered: the retention is off and the deletion is total (ADR-047). */
    @Test
    void whoDonatedAndLeftIsNotKeptEither() throws Exception {
        Donor donor = withEmail();
        waitForTheInbox(publish("appointments.donation.recorded", UUID.randomUUID().toString(), 0, """
                {"donationId":"%s","appointmentId":"%s","donorId":"%s","date":"2027-01-01"}"""
                .formatted(UUID.randomUUID(), UUID.randomUUID(), donor.id())).eventId());
        donors.change(donor.id(), Recipient::erase);

        problem(409, "donor-not-reachable", ask(donor.id(), key()), admin);
        assertThat(jdbc.sql("SELECT (SELECT count(*) FROM contact WHERE donor_id = :d) "
                + "+ (SELECT count(*) FROM retained_contact WHERE donor_id = :d)").param("d", donor.id())
                .query(Long.class).single()).isZero();
    }

    /** One that was kept while it was on goes away when it is switched off. */
    @Test
    void switchedOffItDeletesWhatItHadKept() {
        UUID donor = UUID.randomUUID();
        jdbc.sql("INSERT INTO retained_contact (donor_id, email, expires_at) VALUES (?, ?, now() + interval '1 day')")
                .params(donor, new byte[] {1}).update();

        retained.purge();

        assertThat(jdbc.sql("SELECT count(*) FROM retained_contact").query(Long.class).single()).isZero();
    }

    @Test
    void theNewestFirstByPages() throws Exception {
        Donor donor = donor();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CLOCK.advance(java.time.Duration.ofSeconds(1));
            ids.addFirst(json(201, ask(donor.id(), key()), admin).path("id").asString());
        }

        JsonNode page = json(200, list(donor.id()).param("page", "0").param("size", "2"), admin);

        assertThat(page.path("items").valueStream().map(i -> i.path("id").asString())).isEqualTo(ids.subList(0, 2));
        assertThat(page.path("totalItems").asInt()).isEqualTo(3);
        assertThat(page.path("totalPages").asInt()).isEqualTo(2);
        assertThat(page.path("donorId").asString()).isEqualTo(donor.id().toString());
    }

    @Test
    void theKeyIsRequired() throws Exception {
        problem(400, "idempotency-key-required", ask(donor().id(), null), admin);
        problem(400, "idempotency-key-required", ask(donor().id(), " "), admin);
        problem(400, "idempotency-key-invalid", ask(donor().id(), "short"), admin);
        problem(400, "idempotency-key-invalid", ask(donor().id(), "with a space"), admin);
        problem(400, "idempotency-key-invalid", ask(donor().id(), "x".repeat(65)), admin);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"donorId\":null}", "{\"donorId\":\"x\"}"})
    void theDonorIsRequired(String body) throws Exception {
        assertThat(problem(400, "invalid-request", body(post(REQUESTS).header("Idempotency-Key", key()), body), admin)
                .at("/fields/0").asString()).isEqualTo("donorId");
    }

    @Test
    void thePageNeedsADonor() throws Exception {
        assertThat(problem(400, "invalid-request", get(REQUESTS), admin).at("/fields/0").asString())
                .isEqualTo("donorId");
    }

    @Test
    void onlyAnAdministratorAsks() throws Exception {
        for (String role : List.of("donor", "recruitment", "logistics", "hospital", "auditor", "agent")) {
            assertThat(call(ask(UUID.randomUUID(), key()), as(role)).getStatus()).as(role).isEqualTo(403);
            assertThat(call(list(UUID.randomUUID()), as(role)).getStatus()).as(role).isEqualTo(403);
        }
        assertThat(call(ask(UUID.randomUUID(), key()), null).getStatus()).isEqualTo(401);
    }

    static JwtRequestPostProcessor administrator(String user) {
        return jwt().jwt(j -> j.subject(user)).authorities(new SimpleGrantedAuthority("ROLE_administrator"));
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    static MockHttpServletRequestBuilder ask(UUID donor, String key) {
        MockHttpServletRequestBuilder request = body(post(REQUESTS), "{\"donorId\":\"" + donor + "\"}");
        return key == null ? request : request.header("Idempotency-Key", key);
    }

    static MockHttpServletRequestBuilder list(UUID donor) {
        return get(REQUESTS).param("donorId", donor.toString());
    }

    private Donor withEmail() throws Exception {
        Donor donor = donor();
        json(200, get(BASE + "/settings"), donor.token());
        return donor;
    }

    private long messages(UUID donor) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor).query(Long.class).single();
    }
}

package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ec.yawar.notifications.application.contact.InvitationStop;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Texts;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * Stopping the invitations of campaigns from the email, without signing in. The link opens a page of the web app, and
 * only what that page posts stops them: mail filters open every link they see.
 */
class UnsubscribeIT extends InvitationTests {

    private static final String UNSUBSCRIBE = BASE + "/campaigns/unsubscribe";
    private static final String SETTINGS = BASE + "/settings";
    private static final Pattern LINK = Pattern.compile("\n\nSi no quieres recibir más invitaciones a donar, puedes "
            + "pedirlo aquí: http://localhost:5173/unsubscribe#([A-Za-z0-9_-]{43})$");

    @LocalServerPort int port;
    @Autowired InvitationStop stop;
    @Autowired Messages messages;

    /** Each test asks from its own address, so the limit of one does not reach the others. */
    private final String address = "198.51.100." + ThreadLocalRandom.current().nextInt(1, 255);

    @Test
    void theEmailOfAnInvitationEndsWithTheLinkToStopThem() throws Exception {
        Donor donor = withEmail();
        invite(donor);
        sender.run();

        String text = text(donor);
        assertThat(text).startsWith(BODY + "\n\n" + BOOK);
        assertThat(LINK.matcher(text).find()).as("the link to stop, after the one to book").isTrue();
    }

    @Test
    void noOtherMessageHasThatLink() throws Exception {
        Donor donor = withEmail();
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.canDonateAgain());
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.donationThanks(LocalDate.of(2027, 1, 8)));
        sender.run();
        invite(donor);
        sender.run();

        List<String> texts = new ArrayList<>();
        for (String id : mails(donor)) {
            texts.add(mailpit("message/" + id).path("Text").asString());
        }
        assertThat(texts).hasSize(3);
        assertThat(texts.stream().filter(t -> t.contains("/unsubscribe"))).hasSize(1);
    }

    @Test
    void openingTheLinkChangesNothingAndThePostStopsTheInvitations() throws Exception {
        Donor donor = withEmail();
        String code = invitedCode(donor);
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");

        assertThat(call(get(UNSUBSCRIBE).param("code", code), null).getStatus()).isGreaterThanOrEqualTo(400);
        assertThat(call(get("/unsubscribe").param("code", code), null).getStatus()).isGreaterThanOrEqualTo(400);
        assertThat(invitations(donor)).as("a mail filter that opens the link changes nothing").isTrue();

        MockHttpServletResponse answer = call(unsubscribe(code), null);

        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(204);
        assertThat(answer.getContentAsString()).isEmpty();
        MockHttpServletResponse settings = call(get(SETTINGS), donor.token());
        assertThat(codec.mapper().readTree(settings.getContentAsString()).path("campaignInvitations").asBoolean(true))
                .isFalse();
        assertThat(settings.getHeader("ETag")).as("the settings the donor read are stale now").isNotEqualTo(etag);
        assertThat(outcomes(invite(donor))).containsExactly("SKIPPED_OPT_OUT");
    }

    /** It stops the invitations and nothing else. */
    @Test
    void theConsentAndTheOtherMessagesStayAsTheyWere() throws Exception {
        Donor donor = withEmail();
        assertThat(call(unsubscribe(invitedCode(donor)), null).getStatus()).isEqualTo(204);

        JsonNode settings = json(200, get(SETTINGS), donor.token());
        assertThat(settings.path("campaignInvitations").asBoolean(true)).isFalse();
        assertThat(settings.at("/consents/communications").asBoolean()).isTrue();
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.canDonateAgain());
        sender.run();
        assertThat(mails(donor)).as("the invitation and the message that can still come").hasSize(2);
    }

    /** Used, expired or made up: who asks learns nothing, and nothing changes. */
    @Test
    void aCodeThatDoesNotWorkIsAnsweredTheSame() throws Exception {
        Donor again = withEmail();
        String used = invitedCode(again);
        MockHttpServletResponse worked = call(unsubscribe(used), null);
        assertThat(worked.getStatus()).isEqualTo(204);
        turnOn(again);
        Donor late = withEmail();
        String expired = invitedCode(late);
        CLOCK.advance(Duration.ofDays(90));

        List<MockHttpServletResponse> answers = List.of(worked, call(unsubscribe(used), null),
                call(unsubscribe(expired), null), call(unsubscribe("x".repeat(43)), null));

        for (MockHttpServletResponse answer : answers) {
            assertThat(answer.getStatus()).isEqualTo(204);
            assertThat(answer.getContentAsString()).isEmpty();
            assertThat(answer.getHeaderNames()).containsExactlyInAnyOrderElementsOf(worked.getHeaderNames());
        }
        assertThat(invitations(again)).as("a code works once").isTrue();
        assertThat(invitations(late)).as("a code works for 90 days").isTrue();
    }

    @Test
    void theCodeWorksUntilTheNinetyDaysEnd() throws Exception {
        Donor donor = withEmail();
        String code = invitedCode(donor);
        CLOCK.advance(Duration.ofDays(90).minusMinutes(5));

        assertThat(call(unsubscribe(code), null).getStatus()).isEqualTo(204);
        assertThat(invitations(donor)).isFalse();
    }

    /** The code is the whole proof: whoever holds the link stops the invitations of its donor, and of nobody else. */
    @Test
    void theCodeSaysWhoseInvitationsStop() throws Exception {
        Donor donor = withEmail();
        Donor other = withEmail();
        String code = invitedCode(donor);

        assertThat(call(unsubscribe(code), other.token()).getStatus()).isEqualTo(204);

        assertThat(invitations(donor)).isFalse();
        assertThat(invitations(other)).isTrue();
    }

    @Test
    void theCodeIsStoredAsAHash() throws Exception {
        Donor donor = withEmail();
        String code = invitedCode(donor);

        assertThat(jdbc.sql("SELECT string_agg(c::text, ' ') FROM campaign_stop_code c WHERE donor_id = ?")
                .param(donor.id()).query(String.class).single()).isNotBlank().doesNotContain(code);
    }

    @Test
    void aRequestWithoutACodeIsRefused() throws Exception {
        for (String body : List.of("{}", "{\"code\":\"\"}", "{\"code\":\"   \"}", "{\"code\":null}",
                "{\"code\":\"" + "x".repeat(201) + "\"}")) {
            JsonNode problem = problem(400, "invalid-request", from(address, body(post(UNSUBSCRIBE), body)), null);
            assertThat(problem.path("fields").valueStream().map(JsonNode::asString)).as(body).containsExactly("code");
        }
        problem(400, "invalid-request", from(address, body(post(UNSUBSCRIBE), "code=abc")), null);
    }

    /** By address, in the minute of the clock: nobody tries codes one after another. */
    @Test
    void tooManyRequestsFromOneAddressAreStopped() throws Exception {
        CLOCK.stopAt(someMinuteSoon().plusSeconds(20));
        for (int i = 0; i < 10; i++) {
            assertThat(call(unsubscribe("guess-" + i), null).getStatus()).as("request %d", i + 1).isEqualTo(204);
        }

        MockHttpServletResponse refused = call(unsubscribe("guess-10"), null);
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isEqualTo("40");
        problem(429, "unsubscribe-limit", unsubscribe("guess-11"), null);
        assertThat(call(from("203.0.113.9", body(post(UNSUBSCRIBE), "{\"code\":\"guess\"}")), null).getStatus())
                .as("another address").isEqualTo(204);

        CLOCK.advance(Duration.ofSeconds(40));
        assertThat(call(unsubscribe("guess-12"), null).getStatus()).isEqualTo(204);
    }

    /** A code that is right does not get through a limit that was reached. */
    @Test
    void theLimitComesBeforeTheCode() throws Exception {
        Donor donor = withEmail();
        String code = invitedCode(donor);
        CLOCK.stopAt(someMinuteSoon());
        for (int i = 0; i < 10; i++) {
            call(unsubscribe("guess-" + i), null);
        }

        assertThat(call(unsubscribe(code), null).getStatus()).isEqualTo(429);
        assertThat(invitations(donor)).isTrue();
    }

    /**
     * Behind the API Gateway every request comes from the same proxy. The address that counts is the one the proxy
     * adds at the end of X-Forwarded-For; what the caller wrote before it is not believed.
     */
    @Test
    void behindTheGatewayTheAddressIsTheOneOfThePerson() throws Exception {
        CLOCK.stopAt(someMinuteSoon());
        String person = "203.0.113." + ThreadLocalRandom.current().nextInt(1, 255);
        for (int i = 0; i < 10; i++) {
            assertThat(throughTheGateway(person)).as("request %d", i + 1).isEqualTo(204);
        }

        assertThat(throughTheGateway(person)).isEqualTo(429);
        assertThat(throughTheGateway("192.0.2.77, " + person)).as("with a first address made up").isEqualTo(429);
        assertThat(throughTheGateway(address)).as("another person through the same gateway").isEqualTo(204);
    }

    @Test
    void theDeletedAccountLeavesNoCodes() throws Exception {
        Donor donor = withEmail();
        String code = invitedCode(donor);
        assertThat(codes(donor)).isEqualTo(1);

        donors.change(donor.id(), r -> r.erase());

        assertThat(codes(donor)).isZero();
        assertThat(call(unsubscribe(code), null).getStatus()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT count(*) FROM campaign_opt_out WHERE donor_id = ?").param(donor.id())
                .query(Long.class).single()).isZero();
    }

    @Test
    void theCodesThatExpiredAreRemoved() throws Exception {
        Donor old = withEmail();
        invitedCode(old);
        CLOCK.advance(Duration.ofDays(90));
        Donor recent = withEmail();
        String code = invitedCode(recent);

        stop.purge();

        assertThat(codes(old)).isZero();
        assertThat(codes(recent)).isEqualTo(1);
        assertThat(call(unsubscribe(code), null).getStatus()).isEqualTo(204);
        assertThat(invitations(recent)).isFalse();
    }

    /** The start of a minute that no other test counts in, near enough for a code of today to be valid. */
    private static Instant someMinuteSoon() {
        return Instant.now().truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofHours(ThreadLocalRandom.current()
                .nextInt(1, 1000)));
    }

    /** The code of the link of the only email of the donor, which is an invitation. */
    private String invitedCode(Donor donor) throws Exception {
        invite(donor);
        sender.run();
        Matcher link = LINK.matcher(text(donor));
        assertThat(link.find()).as("the invitation has the link to stop").isTrue();
        return link.group(1);
    }

    private String text(Donor donor) throws Exception {
        return onlyMail(donor).path("Text").asString().replace("\r", "").strip();
    }

    private boolean invitations(Donor donor) throws Exception {
        return json(200, get(SETTINGS), donor.token()).path("campaignInvitations").asBoolean();
    }

    private void turnOn(Donor donor) throws Exception {
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");
        assertThat(call(body(put(SETTINGS)
                .header("If-Match", etag), "{\"channel\":\"EMAIL\",\"campaignInvitations\":true}"), donor.token())
                .getStatus()).isEqualTo(200);
    }

    /** A real request to the port of the service, as the gateway makes it: from a private address, with the header. */
    private int throughTheGateway(String forwardedFor) throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + UNSUBSCRIBE))
                    .header("Content-Type", "application/json").header("X-Forwarded-For", forwardedFor)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"guess\"}")).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private long codes(Donor donor) {
        return jdbc.sql("SELECT count(*) FROM campaign_stop_code WHERE donor_id = ?").param(donor.id())
                .query(Long.class).single();
    }

    private MockHttpServletRequestBuilder unsubscribe(String code) {
        return from(address, body(post(UNSUBSCRIBE), codec.mapper().createObjectNode().put("code", code).toString()));
    }

    private static MockHttpServletRequestBuilder from(String address, MockHttpServletRequestBuilder request) {
        return request.with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
    }
}

package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

/** Linking a Telegram chat with the one-time code, against a Telegram of the tests. */
@ExtendWith(OutputCaptureExtension.class)
class TelegramLinkIT extends ApiIT {

    private static final String LINKS = BASE + "/telegram-links";
    private static final String LINK = BASE + "/telegram-link";
    private static final String SETTINGS = BASE + "/settings";

    private final String chat = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L));

    @Test
    void theDonorOpensTheLinkAndTheChatIsLinked() throws Exception {
        Donor donor = donor();
        Instant before = Instant.now();
        MockHttpServletResponse response = call(post(LINKS), donor.token());
        JsonNode link = codec.mapper().readTree(response.getContentAsString());

        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(link.path("url").asString()).matches("https://t\\.me/yawar_test_bot\\?start=[A-Za-z0-9_-]{43}");
        assertThat(Instant.parse(link.path("expiresAt").asString())).isBetween(before.plusSeconds(599),
                Instant.now().plusSeconds(601));

        TELEGRAM.write(chat, "/start " + codeOf(link));

        assertThat(answer()).contains("Listo");
        JsonNode settings = json(200, get(SETTINGS), donor.token());
        assertThat(settings.path("channel").asString()).isEqualTo("TELEGRAM");
        assertThat(settings.path("effectiveChannel").asString()).isEqualTo("TELEGRAM");
        assertThat(settings.at("/telegram/available").asBoolean()).isTrue();
        assertThat(settings.at("/telegram/linked").asBoolean()).isTrue();
        assertThat(settings.at("/telegram/chatId").asString()).isEqualTo(chat);
        assertThat(settings.at("/telegram/linkedAt").asString()).isNotBlank();
        assertThat(jdbc.sql("SELECT c::text || encode(chat_id, 'escape') FROM contact c WHERE donor_id = ?")
                .param(donor.id()).query(String.class).single()).doesNotContain(chat);
    }

    /** Used, expired, replaced, cancelled or made up: nobody learns which one it was. */
    @Test
    void aCodeThatDoesNotWorkIsAlwaysAnsweredTheSame() throws Exception {
        Set<String> answers = new HashSet<>();
        Donor donor = donor();

        String used = code(donor);
        TELEGRAM.write("111" + chat, "/start " + used);
        await().atMost(PATIENCE).until(() -> TELEGRAM.sentTo("111" + chat).size() == 1);
        TELEGRAM.write(chat, "/start " + used);
        answers.add(answer());

        String replaced = code(donor);
        code(donor);
        TELEGRAM.write(chat, "/start " + replaced);
        answers.add(answer());

        String expired = code(donor);
        CLOCK.advance(Duration.ofMinutes(10));
        TELEGRAM.write(chat, "/start " + expired);
        answers.add(answer());

        TELEGRAM.write(chat, "/start " + "x".repeat(43));
        answers.add(answer());

        assertThat(answers).hasSize(1);
        assertThat(answers.iterator().next()).contains("Pide uno nuevo");
        assertThat(json(200, get(SETTINGS), donor.token()).at("/telegram/chatId").asString()).isEqualTo("111" + chat);
    }

    @Test
    void theCodeIsStoredAsAHash() throws Exception {
        String code = code(donor());

        assertThat(jdbc.sql("SELECT string_agg(l::text, ' ') FROM telegram_link l").query(String.class).single())
                .doesNotContain(code);
    }

    @Test
    void aChatThatGuessesIsStopped() throws Exception {
        for (int i = 0; i < 5; i++) {
            TELEGRAM.write(chat, "/start guess" + i);
            answer();
        }
        Donor donor = donor();
        TELEGRAM.write(chat, "/start " + code(donor));

        assertThat(answer()).contains("Pide uno nuevo");
        assertThat(json(200, get(SETTINGS), donor.token()).at("/telegram/linked").asBoolean()).isFalse();
    }

    @Test
    void onlyFiveLinksAnHour() throws Exception {
        Donor donor = donor();
        for (int i = 0; i < 5; i++) {
            code(donor);
        }

        MockHttpServletResponse refused = call(post(LINKS), donor.token());
        problem(429, "telegram-link-limit", post(LINKS), donor.token());
        assertThat(Integer.parseInt(refused.getHeader("Retry-After"))).isBetween(3500, 3600);

        CLOCK.advance(Duration.ofHours(1));
        code(donor);
    }

    @Test
    void unlinkingForgetsTheChatAndThePendingLink() throws Exception {
        Donor donor = donor();
        TELEGRAM.write(chat, "/start " + code(donor));
        answer();
        String pending = code(donor);

        assertThat(call(delete(LINK), donor.token()).getStatus()).isEqualTo(204);
        assertThat(call(delete(LINK), donor.token()).getStatus()).as("again").isEqualTo(204);

        JsonNode settings = json(200, get(SETTINGS), donor.token());
        assertThat(settings.path("channel").asString()).isEqualTo("EMAIL");
        assertThat(settings.at("/telegram/chatId").isNull()).isTrue();
        TELEGRAM.write(chat, "/start " + pending);
        assertThat(answer()).contains("Pide uno nuevo");
    }

    @Test
    void theDeletedAccountLeavesNoLink() throws Exception {
        Donor donor = donor();
        String code = code(donor);
        donors.change(donor.id(), r -> r.erase());

        assertThat(jdbc.sql("SELECT count(*) FROM telegram_link WHERE donor_id = ?").param(donor.id())
                .query(Long.class).single()).isZero();
        TELEGRAM.write(chat, "/start " + code);
        assertThat(answer()).contains("Pide uno nuevo");
    }

    @Test
    void aDonorThatIsNotKnownYetIsAskedToWait() throws Exception {
        problem(409, "donor-not-ready", post(LINKS), unknownDonor().token());
        problem(409, "donor-not-ready", delete(LINK), unknownDonor().token());
    }

    @ParameterizedTest
    @ValueSource(strings = {"logistics", "administrator", "recruitment", "hospital", "auditor"})
    void onlyADonorLinks(String role) throws Exception {
        assertThat(call(post(LINKS), as(role)).getStatus()).isEqualTo(403);
        assertThat(call(delete(LINK), as(role)).getStatus()).isEqualTo(403);
    }

    /** A group would let others read the messages; other texts get no answer. */
    @Test
    void groupsAndOtherTextsAreIgnored() throws Exception {
        Donor donor = donor();
        TELEGRAM.write("-" + chat, "group", "/start " + code(donor));
        TELEGRAM.write(chat, "hola");
        TELEGRAM.write(chat, "/start guess");

        assertThat(answer()).contains("Pide uno nuevo");
        assertThat(TELEGRAM.sentTo(chat)).hasSize(1);
        assertThat(TELEGRAM.sentTo("-" + chat)).isEmpty();
        assertThat(json(200, get(SETTINGS), donor.token()).at("/telegram/linked").asBoolean()).isFalse();
    }

    @Test
    void anOutageOfTelegramIsSurvivedAndNeitherTheTokenNorTheChatIsLogged(CapturedOutput output) throws Exception {
        TELEGRAM.failPolls(2);
        await().atMost(PATIENCE).until(() -> TELEGRAM.failingPollsLeft() == 0);
        Donor donor = donor();
        String code = code(donor);
        TELEGRAM.write(chat, "/start " + code);

        assertThat(answer()).contains("Listo");
        assertThat(output.getAll()).doesNotContain(FakeTelegram.TOKEN, "TEST-TOKEN", chat, code, donor.email());
    }

    /** Telegram gives each update to one reader: the replica that holds the lock. */
    @Test
    void onlyOneReplicaReads() {
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(jdbc.sql(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('notifications.telegram', 0))").query(Boolean.class)
                .single()).isFalse());
    }

    private String code(Donor donor) throws Exception {
        return codeOf(json(201, post(LINKS), donor.token()));
    }

    private static String codeOf(JsonNode link) {
        return link.path("url").asString().replaceAll(".*start=", "");
    }

    private int answered;

    /** The next answer the bot gives to the chat of the test. */
    private String answer() {
        int expected = ++answered;
        await().atMost(PATIENCE).until(() -> TELEGRAM.sentTo(chat).size() >= expected);
        List<FakeTelegram.Sent> all = TELEGRAM.sentTo(chat);
        return all.get(expected - 1).text();
    }
}

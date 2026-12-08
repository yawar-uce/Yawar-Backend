package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * HU-05 scenario 1: the donor deletes the account. Personal data is anonymized and the donation history stays without
 * identity (ADR-047).
 */
@ExtendWith(OutputCaptureExtension.class)
class Hu05AccountDeletionIT extends AbstractDonorsIT {

    private static final String ME = "/api/v1/donors/me";

    @Autowired DataSource dataSource;

    private final UUID sub = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();
    private final String email = "ana." + sub + "@example.test";
    private String donor;

    @BeforeEach
    void register() throws Exception {
        donor = registerDonor(sub);
    }

    @Test
    void hu05_sc1_personalDataIsAnonymizedAndTheDonationHistoryIsKeptWithoutIdentity() throws Exception {
        fillEverything();
        var auditBefore = auditTrail();
        long versionBefore = version();
        long staffRows = count("profile_audit", "actor_user_id = ?", staff);

        deleteAccount(token(sub, email), "  " + email.toUpperCase() + " ")
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        Map<String, Object> row = jdbc.sql("SELECT * FROM donor WHERE id = ?").param(id()).query().singleRow();
        assertThat(row.get("user_id")).isNotEqualTo(sub);
        assertThat(row.get("anonymized_at")).isNotNull();
        assertThat(row.get("profile_complete")).isEqualTo(false);
        for (String column : List.of("blood_type", "blood_type_key_id", "blood_type_confirmed_at", "birth_date", "sex",
                "weight", "preferred_point_id", "phone", "telegram_username", "preferred_channel")) {
            assertThat(row.get(column)).as(column).isNull();
        }
        // The donation history stays under the donor id.
        assertThat(count("last_donation", "donor_id = ? AND donation_date = DATE '2026-06-01'", id())).isEqualTo(1);
        assertThat(count("consent", "donor_id = ? AND revoked_at IS NULL", id())).isZero();
        assertThat(count("consent", "donor_id = ?", id())).isEqualTo(2);

        // One event per consent, each newer than the last; the one that covers everything is the newest.
        var events = jdbc.sql("SELECT payload ->> 'purpose' AS purpose, aggregate_version FROM outbox "
                        + "WHERE aggregate_id = ? AND event_type = 'donors.consent.revoked' ORDER BY aggregate_version")
                .param(donor).query().listOfRows();
        assertThat(events).extracting(e -> e.get("purpose")).containsExactly("COMMUNICATIONS", "DATA_PROCESSING");
        assertThat(events).extracting(e -> e.get("aggregate_version"))
                .containsExactly(versionBefore + 1, versionBefore + 2);
        assertThat(version()).isGreaterThan(versionBefore + 2);

        // The audit says what changed and when, without values or the donor's identity.
        assertThat(auditTrail()).isEqualTo(auditBefore).isNotEmpty();
        assertThat(count("profile_audit", "donor_id = ? AND (previous_value IS NOT NULL OR key_id IS NOT NULL)", id()))
                .isZero();
        assertThat(count("profile_audit", "actor_user_id = ?", sub)).isZero();
        assertThat(count("profile_audit", "actor_user_id = ?", staff)).isEqualTo(staffRows).isPositive();
        assertThat(count("profile_audit", "donor_id = ? AND actor_user_id = '00000000-0000-0000-0000-000000000000'",
                id())).isEqualTo(auditBefore.size() - staffRows);
        assertThat(count("blood_type_correction", "donor_id = ? AND resolved_at IS NOT NULL AND resolved_by IS NULL",
                id())).isEqualTo(1);
    }

    @Test
    void noPersonalValueOfTheAccountRemainsInAnyTable(CapturedOutput output) throws Exception {
        String phone = "09" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
        String telegram = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        UUID point = UUID.randomUUID();
        save(sub, "0", """
                {"birthDate":"1971-02-23","sex":"FEMALE","weightKg":61.37,"bloodType":"O+","phone":"%s",
                 "telegramUsername":"%s","preferredChannel":"TELEGRAM","preferredPointId":"%s"}"""
                .formatted(phone, telegram, point));
        // A second save puts the first values in the audit.
        save(sub, "1", "{}");
        save(sub, "2", """
                {"birthDate":"1971-02-23","phone":"%s","telegramUsername":"%s"}""".formatted(phone, telegram));
        confirm(donor, "AB-");

        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());

        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = 'public' AND table_type = 'BASE TABLE'").query(String.class).list();
        assertThat(tables).contains("donor", "consent", "profile_audit", "blood_type_correction", "last_donation",
                "outbox", "inbox", "deleted_account");
        for (String table : tables) {
            String rows = jdbc.sql("SELECT coalesce(string_agg(t::text, ' '), '') FROM " + table + " t")
                    .query(String.class).single();
            assertThat(rows).as(table).doesNotContain(sub.toString(), email, phone, telegram, point.toString(),
                    "1971-02-23", "61.37");
        }
        assertThat(output.getAll()).doesNotContain(email, phone, telegram);
        // The deletion record is a hash and a time, no donor id. Its time still matches anonymized_at, so it is not
        // unlinkable for whoever knows the sub (known limit, ADR-047).
        assertThat(jdbc.sql("SELECT column_name FROM information_schema.columns WHERE table_name = 'deleted_account'")
                .query(String.class).list()).containsExactlyInAnyOrder("sub_hash", "deleted_at");
        assertThat(count("deleted_account", "sub_hash = sha256(convert_to(?, 'UTF8'))", sub.toString())).isEqualTo(1);
    }

    @Test
    void repeatingTheDeletionDeletesNothingMoreAndMovesTheCutoffForward() throws Exception {
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        long version = version();
        var tombstone = deletedAt(sub);

        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());

        assertThat(version()).isEqualTo(version);
        assertThat(deletedAt(sub)).isAfter(tombstone);
        assertThat(revocationEvents()).isEqualTo(1);
    }

    @Test
    void aSignInBeforeTheDeletionCreatesNoNewProfileButALaterOneDoes() throws Exception {
        Instant before = Instant.now().minusSeconds(60);
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        Instant after = Instant.now().plusSeconds(2);

        for (JwtRequestPostProcessor old : List.of(
                signedIn(sub, before, before),
                // A refreshed token: issued after the deletion, from a sign-in made before it.
                signedIn(sub, before, after),
                // Without auth_time there is no telling, whatever iat says.
                signedIn(sub, null, after))) {
            mvc.perform(get(ME).with(old))
                    .andExpect(status().isGone())
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/account-deleted"));
        }
        assertThat(count("donor", "user_id = ?", sub)).isZero();

        String fresh = JsonPath.read(mvc.perform(get(ME).with(signedIn(sub, after, after)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileComplete").value(false))
                .andExpect(jsonPath("$.consents.length()").value(1))
                .andReturn().getResponse().getContentAsString(), "$.id");
        assertThat(fresh).isNotEqualTo(donor);

        // The new profile can be deleted too, which moves the remembered time forward.
        var first = deletedAt(sub);
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        assertThat(deletedAt(sub)).isAfter(first);
        assertThat(count("donor", "user_id = ?", sub)).isZero();
    }

    @Test
    void anAccountThatNeverHadAProfileCanBeDeletedToo() throws Exception {
        UUID unknown = UUID.randomUUID();

        deleteAccount(token(unknown, email), email).andExpect(status().isNoContent());

        mvc.perform(get(ME).with(donorToken(unknown))).andExpect(status().isGone());
        assertThat(count("donor", "user_id = ?", unknown)).isZero();
    }

    @Test
    void theOtherOperationsFindNoProfileAfterTheDeletion() throws Exception {
        fillEverything();
        long version = deleteAndReturnVersion();

        mvc.perform(put(ME).with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"0991234567\"}"))
                .andExpect(status().isNotFound());
        consent(sub, true).andExpect(status().isNotFound());
        consent(sub, false).andExpect(status().isNotFound());
        mvc.perform(get(ME + "/export").with(donorToken(sub))).andExpect(status().isNotFound());
        mvc.perform(post(ME + "/blood-type-correction").with(donorToken(sub))).andExpect(status().isNotFound());
        // Staff cannot put health data back on the anonymized donor.
        staffConfirms(donor, "A-").andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/donors/blood-type-corrections").with(staffToken()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(donor))));
        assertThat(count("donor", "id = ? AND blood_type IS NULL", id())).isEqualTo(1);
        assertThat(version()).isEqualTo(version);
    }

    @Test
    void anEmailThatDoesNotConfirmTheAccountGets422WithoutRevealingItAndChangesNothing() throws Exception {
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        requests.add(delete(ME).with(token(sub, email)));
        for (String body : List.of("{}", "{\"email\":null}", "{\"email\":\"\"}", "{\"email\":\"eva@example.test\"}")) {
            requests.add(delete(ME).with(token(sub, email)).contentType(MediaType.APPLICATION_JSON).content(body));
        }
        // A token without email cannot confirm anything.
        requests.add(delete(ME).with(donorToken(sub)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\"}".formatted(email)));

        for (MockHttpServletRequestBuilder request : requests) {
            String body = mvc.perform(request)
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/email-not-confirmed"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(email, "@example.test");
        }

        assertUntouched();
    }

    @Test
    void withoutATokenItIsUnauthorized() throws Exception {
        mvc.perform(delete(ME).contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"%s\"}".formatted(email)))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));

        assertUntouched();
    }

    @Test
    void withoutTheDonorRoleOrWithAnyStaffRoleItIsForbidden() throws Exception {
        for (String role : List.of("recruitment", "logistics", "hospital", "administrator", "auditor", "agent")) {
            for (List<String> roles : List.of(List.of(role), List.of("donor", role))) {
                var token = jwt().jwt(j -> j.subject(sub.toString()).claim("email", email))
                        .authorities(roles.stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                                .toArray(SimpleGrantedAuthority[]::new));
                deleteAccount(token, email).andExpect(status().isForbidden()).andExpect(content().string(""));
            }
        }

        assertUntouched();
    }

    @Test
    void simultaneousDeletionsAllSucceedAndAnnounceEachConsentOnce() throws Exception {
        consent(sub, true).andExpect(status().isOk());
        Callable<Integer> call = () -> deleteAccount(token(sub, email), email).andReturn().getResponse().getStatus();

        assertThat(atOnce(List.of(call, call, call, call, call, call, call, call))).containsOnly(204);

        assertThat(revocationEvents()).isEqualTo(2);
        assertThat(count("deleted_account", "sub_hash = sha256(convert_to(?, 'UTF8'))", sub.toString())).isEqualTo(1);
    }

    @Test
    void changesRacingTheDeletionLeaveNothingBehind() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID account = UUID.randomUUID();
            String id = registerDonor(account);
            save(account, "0", "{\"bloodType\":\"O+\"}");
            confirm(id, "O+");
            MockMvc api = mvc;

            List<Integer> statuses = atOnce(List.of(
                    () -> deleteAccount(token(account, email), email).andReturn().getResponse().getStatus(),
                    () -> api.perform(put(ME).with(donorToken(account)).header(HttpHeaders.IF_MATCH, "\"1\"")
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"0991234567\"}"))
                            .andReturn().getResponse().getStatus(),
                    () -> consent(account, true).andReturn().getResponse().getStatus(),
                    () -> api.perform(post(ME + "/blood-type-correction").with(donorToken(account)))
                            .andReturn().getResponse().getStatus(),
                    () -> staffConfirms(id, "A-").andReturn().getResponse().getStatus()));

            assertThat(statuses).allMatch(s -> s < 500);
            // The deletion may lose to a simultaneous change; the donor repeats it.
            assertThat(statuses.get(0)).isIn(204, 409);
            deleteAccount(token(account, email), email).andExpect(status().isNoContent());
            UUID donorId = UUID.fromString(id);
            assertThat(count("donor", "id = ? AND anonymized_at IS NOT NULL AND phone IS NULL AND blood_type IS NULL",
                    donorId)).isEqualTo(1);
            assertThat(count("consent", "donor_id = ? AND revoked_at IS NULL", donorId)).isZero();
            assertThat(count("blood_type_correction", "donor_id = ? AND resolved_at IS NULL", donorId)).isZero();
            assertThat(count("profile_audit", "donor_id = ? AND previous_value IS NOT NULL", donorId)).isZero();
        }
    }

    @Test
    void aFirstReadRacingTheDeletionLeavesNoProfileForTheOldToken() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID account = UUID.randomUUID();

            atOnce(List.of(
                    () -> deleteAccount(token(account, email), email).andReturn().getResponse().getStatus(),
                    () -> mvc.perform(get(ME).with(donorToken(account))).andReturn().getResponse().getStatus()));

            assertThat(count("donor", "user_id = ?", account)).isZero();
        }
    }

    @Test
    void aDonorLockedByAnotherChangeGetsConflictAndNothingIsDeleted() throws Exception {
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT 1 FROM donor WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, id());
                lock.execute();

                deleteAccount(token(sub, email), email)
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/concurrent-change"));
            } finally {
                other.rollback();
            }
        }

        assertUntouched();
    }

    private void assertUntouched() {
        assertThat(count("donor", "user_id = ? AND anonymized_at IS NULL AND version = 0", sub)).isEqualTo(1);
        assertThat(count("consent", "donor_id = ? AND revoked_at IS NULL", id())).isEqualTo(1);
        assertThat(count("deleted_account", "sub_hash = sha256(convert_to(?, 'UTF8'))", sub.toString())).isZero();
        assertThat(revocationEvents()).isZero();
    }

    /** Profile, consents, an audit with rows of the donor and of staff, an open correction and a past donation. */
    private void fillEverything() throws Exception {
        save(sub, "0", """
                {"birthDate":"1996-03-14","sex":"FEMALE","weightKg":60,"bloodType":"O+","phone":"0991234567",
                 "telegramUsername":"ana_prueba","preferredChannel":"EMAIL"}""");
        consent(sub, true).andExpect(status().isOk());
        confirm(donor, "A-");
        mvc.perform(post(ME + "/blood-type-correction").with(donorToken(sub))).andExpect(status().isAccepted());
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, aggregate_version) "
                + "VALUES (?, DATE '2026-06-01', 1)").param(id()).update();
    }

    private List<Map<String, Object>> auditTrail() {
        return jdbc.sql("SELECT id, field, changed_at FROM profile_audit WHERE donor_id = ? ORDER BY id")
                .param(id()).query().listOfRows();
    }

    private UUID id() {
        return UUID.fromString(donor);
    }

    private long version() {
        return jdbc.sql("SELECT version FROM donor WHERE id = ?").param(id()).query(Long.class).single();
    }

    private long deleteAndReturnVersion() throws Exception {
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        return version();
    }

    private Instant deletedAt(UUID subject) {
        return jdbc.sql("SELECT deleted_at FROM deleted_account WHERE sub_hash = sha256(convert_to(?, 'UTF8'))")
                .param(subject.toString())
                .query((rs, n) -> rs.getTimestamp("deleted_at").toInstant())
                .single();
    }

    private long revocationEvents() {
        return count("outbox", "event_type = 'donors.consent.revoked' AND aggregate_id = ?", donor);
    }

    /** Runs the calls at the same moment and returns their results in order. */
    private static List<Integer> atOnce(List<Callable<Integer>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<Integer>> running = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> result : running) {
                results.add(result.get());
            }
            return results;
        }
    }

    private static JwtRequestPostProcessor token(UUID subject, String email) {
        return jwt().jwt(j -> j.subject(subject.toString()).claim("email", email))
                .authorities(new SimpleGrantedAuthority("ROLE_donor"));
    }

    /** A donor token with its {@code iat} and, unless null, the {@code auth_time} Keycloak sends in seconds. */
    private static JwtRequestPostProcessor signedIn(UUID subject, Instant authTime, Instant issuedAt) {
        return jwt().jwt(j -> {
            j.subject(subject.toString()).issuedAt(issuedAt).expiresAt(issuedAt.plusSeconds(300))
                    .claim("privacy_consent", List.of("accepted"));
            if (authTime != null) {
                j.claim("auth_time", authTime.getEpochSecond());
            }
        }).authorities(new SimpleGrantedAuthority("ROLE_donor"));
    }

    private JwtRequestPostProcessor staffToken() {
        return jwt().jwt(j -> j.subject(staff.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_recruitment"));
    }

    private ResultActions deleteAccount(JwtRequestPostProcessor token, String typed) throws Exception {
        return mvc.perform(delete(ME).with(token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\"}".formatted(typed)));
    }

    private String registerDonor(UUID subject) throws Exception {
        return JsonPath.read(mvc.perform(get(ME).with(donorToken(subject))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void save(UUID subject, String version, String body) throws Exception {
        mvc.perform(put(ME).with(donorToken(subject)).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private ResultActions consent(UUID subject, boolean granted) throws Exception {
        return mvc.perform(post(ME + "/consents").with(donorToken(subject)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"COMMUNICATIONS\",\"granted\":%s}".formatted(granted)));
    }

    private ResultActions staffConfirms(String donorId, String bloodType) throws Exception {
        return mvc.perform(put("/api/v1/donors/{id}/blood-type", donorId).with(staffToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"%s\"}".formatted(bloodType)));
    }

    private void confirm(String donorId, String bloodType) throws Exception {
        staffConfirms(donorId, bloodType).andExpect(status().isNoContent());
    }
}

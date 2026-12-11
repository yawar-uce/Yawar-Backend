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
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ec.yawar.donors.application.KeycloakAccountRemoval;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * HU-05 scenario 1: the donor deletes the account. Personal data is anonymized and the donation history stays without
 * identity (ADR-047), and the service deletes the Keycloak account, here a stub of its token and Admin APIs.
 */
@ExtendWith(OutputCaptureExtension.class)
class Hu05AccountDeletionIT extends AbstractDonorsIT {

    private static final String ME = "/api/v1/donors/me";
    private static final KeycloakStub KEYCLOAK = new KeycloakStub();

    @DynamicPropertySource
    static void keycloak(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> KEYCLOAK.url() + "/realms/yawar-it/protocol/openid-connect/certs");
    }

    @Autowired DataSource dataSource;
    @Autowired KeycloakAccountRemoval removal;
    @Autowired ExternalCallExecutor calls;

    private final UUID sub = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();
    private final String email = "ana." + sub + "@example.test";
    private String donor;

    @BeforeEach
    void register() throws Exception {
        jdbc.sql("DELETE FROM pending_keycloak_deletion").update();
        KEYCLOAK.reset();
        calls.circuitBreaker("keycloak").reset();
        donor = registerDonor(sub);
    }

    @Test
    void hu05_userADeletesTheAccountAndOnlyAIsDeletedInKeycloak(CapturedOutput output) throws Exception {
        UUID other = UUID.randomUUID();
        String otherDonor = registerDonor(other);

        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());

        keycloakDone(sub);
        assertThat(KEYCLOAK.deleted).containsExactly(sub);
        assertThat(KEYCLOAK.asked).containsOnly(sub);
        assertThat(count("donor", "user_id = ? AND anonymized_at IS NULL", other)).isEqualTo(1);
        assertThat(count("consent", "donor_id = ? AND revoked_at IS NULL", UUID.fromString(otherDonor))).isEqualTo(1);
        // Nothing failed, so the audit says nothing about Keycloak.
        assertThat(count("profile_audit", "donor_id = ? AND field LIKE 'keycloak%'", id())).isZero();
        assertThat(output.getAll()).doesNotContain(sub.toString(), email, "it-secret", KeycloakStub.TOKEN);
    }

    @Test
    void anAccountThatKeycloakSaysIsFederatedStaffOrNoDonorIsRefusedAndNothingChanges() throws Exception {
        List<Runnable> accounts = new ArrayList<>();
        accounts.add(() -> KEYCLOAK.federated.add(sub));
        accounts.add(() -> KEYCLOAK.unmanageable.add(sub));
        for (String role : List.of("recruitment", "logistics", "hospital", "administrator", "auditor", "agent")) {
            accounts.add(() -> KEYCLOAK.roles.put(sub, List.of("donor", role)));
        }
        accounts.add(() -> KEYCLOAK.roles.put(sub, List.of("uma_authorization")));

        for (Runnable account : accounts) {
            KEYCLOAK.reset();
            account.run();
            // The token says donor and nothing else: what counts is what Keycloak says now.
            deleteAccount(token(sub, email), email)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/account-not-deletable"));
        }

        assertUntouched();
        assertThat(pending(sub)).isZero();
        assertThat(KEYCLOAK.deleted).isEmpty();
    }

    @Test
    void whenKeycloakCannotBeAskedItAnswers503AndChangesNothing() throws Exception {
        for (String broken : List.of("token", "user", "roles")) {
            KEYCLOAK.reset();
            KEYCLOAK.failing.add(broken);
            deleteAccount(token(sub, email), email)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/identity-unavailable"));
        }
        KEYCLOAK.reset();
        KEYCLOAK.delay = Duration.ofSeconds(3);
        deleteAccount(token(sub, email), email).andExpect(status().isServiceUnavailable());

        assertUntouched();
        assertThat(pending(sub)).isZero();
    }

    @Test
    void aFailureAfterTheAnonymizationIsAuditedAndRetriedUntilKeycloakConfirms(CapturedOutput output)
            throws Exception {
        KEYCLOAK.failing.add("delete");

        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());

        Awaitility.await().until(() -> keycloakAudit().contains("keycloakDeletionFailed"));
        assertThat(count("donor", "id = ? AND anonymized_at IS NOT NULL", id())).isEqualTo(1);
        assertThat(pending(sub)).isEqualTo(1);
        // No new profile while the account is still there, not even from a later sign-in.
        mvc.perform(get(ME).with(signedIn(sub, Instant.now().plusSeconds(5), Instant.now().plusSeconds(5))))
                .andExpect(status().isGone());
        // Not due yet.
        removal.retryDue();
        assertThat(attempts()).isEqualTo(1);

        makeDue();
        removal.retryDue();
        assertThat(attempts()).isEqualTo(2);
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed");

        KEYCLOAK.failing.clear();
        makeDue();
        removal.retryDue();

        assertThat(KEYCLOAK.deleted).containsExactly(sub);
        assertThat(pending(sub)).isZero();
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed", "keycloakDeletionCompleted");
        assertThat(count("profile_audit", "donor_id = ? AND field LIKE 'keycloak%' AND previous_value IS NULL "
                + "AND actor_user_id = '00000000-0000-0000-0000-000000000000'", id())).isEqualTo(2);
        assertThat(output.getAll()).contains("still pending after attempt 2 (HTTP 500)")
                .doesNotContain(sub.toString(), email, "it-secret", KeycloakStub.TOKEN);
    }

    @Test
    void anAccountThatStoppedBeingDeletableWhilePendingIsNotDeleted() throws Exception {
        KEYCLOAK.failing.add("delete");
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        Awaitility.await().until(() -> keycloakAudit().contains("keycloakDeletionFailed"));

        KEYCLOAK.reset();
        KEYCLOAK.federated.add(sub);
        makeDue();
        removal.retryDue();

        assertThat(KEYCLOAK.deleted).isEmpty();
        assertThat(pending(sub)).isZero();
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed", "keycloakDeletionRefused");
    }

    @Test
    void aPendingDeletionThatKeycloakDoesNotAllowForNowIsKeptAndCompletedLater() throws Exception {
        KEYCLOAK.failing.add("delete");
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        Awaitility.await().until(() -> keycloakAudit().contains("keycloakDeletionFailed"));

        // As during a realm import: the account is still a donor's, the permission to delete it is not there yet.
        KEYCLOAK.reset();
        KEYCLOAK.unmanageable.add(sub);
        makeDue();
        removal.retryDue();

        assertThat(KEYCLOAK.deleted).isEmpty();
        assertThat(pending(sub)).isEqualTo(1);
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed");

        KEYCLOAK.unmanageable.clear();
        makeDue();
        removal.retryDue();

        assertThat(KEYCLOAK.deleted).containsExactly(sub);
        assertThat(pending(sub)).isZero();
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed", "keycloakDeletionCompleted");
    }

    @Test
    void replicasRetryingAtOnceDeleteTheAccountOnce() throws Exception {
        KEYCLOAK.failing.add("delete");
        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());
        Awaitility.await().until(() -> keycloakAudit().contains("keycloakDeletionFailed"));
        KEYCLOAK.reset();
        makeDue();

        Callable<Integer> replica = () -> {
            removal.retryDue();
            return 0;
        };
        atOnce(List.of(replica, replica, replica, replica, replica, replica));

        assertThat(KEYCLOAK.deleteCalls).containsExactly(sub);
        assertThat(keycloakAudit()).containsExactly("keycloakDeletionFailed", "keycloakDeletionCompleted");
    }

    @Test
    void anAccountThatKeycloakNoLongerHasCountsAsDeleted() throws Exception {
        KEYCLOAK.deleted.add(sub);

        deleteAccount(token(sub, email), email).andExpect(status().isNoContent());

        keycloakDone(sub);
        assertThat(KEYCLOAK.deleteCalls).containsExactly(sub);
        assertThat(keycloakAudit()).isEmpty();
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
        keycloakDone(sub);

        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = 'public' AND table_type = 'BASE TABLE'").query(String.class).list();
        assertThat(tables).contains("donor", "consent", "profile_audit", "blood_type_correction", "last_donation",
                "outbox", "inbox", "deleted_account", "pending_keycloak_deletion");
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
    void theDeletionPublishesTheFinalEligibilitySnapshotWithoutTheAccountAndScrubsTheEarlierOnes() throws Exception {
        save(sub, "0", """
                {"birthDate":"1996-03-14","sex":"FEMALE"}""");
        consent(sub, true).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT payload ->> 'userId' FROM outbox WHERE aggregate_id = ? "
                + "AND event_type = 'donors.eligibility.changed' ORDER BY aggregate_version")
                .param(donor).query(String.class).list()).containsExactly(sub.toString(), sub.toString());

        long finalVersion = deleteAndReturnVersion();

        var snapshots = jdbc.sql("SELECT aggregate_version, payload::text AS payload FROM outbox WHERE aggregate_id = ? "
                        + "AND event_type = 'donors.eligibility.changed' ORDER BY aggregate_version")
                .param(donor).query().listOfRows();
        // The sign-up (0), the completed profile (1) and the deletion, which is the newest event of the donor: its
        // version is above that of the revocations (the consent grant moved the version to 2, two revocations
        // followed) and equals the stored one.
        assertThat(snapshots).extracting(r -> r.get("aggregate_version")).containsExactly(0L, 1L, finalVersion);
        assertThat(finalVersion).isEqualTo(5);
        var last = snapshots.getLast();
        assertThat(JsonPath.<Boolean>read((String) last.get("payload"), "$.eligible")).isFalse();
        assertThat(JsonPath.<Boolean>read((String) last.get("payload"), "$.profileComplete")).isFalse();
        assertThat(JsonPath.<Object>read((String) last.get("payload"), "$.userId")).isNull();
        assertThat(JsonPath.<Object>read((String) last.get("payload"), "$.nextEligibleDate")).isNull();
        assertThat(JsonPath.<String>read((String) last.get("payload"), "$.donorId")).isEqualTo(donor);
        // The earlier snapshots named the account: not any more, in the table nor in what the relay sends from now on.
        assertThat(count("outbox", "payload::text LIKE ?", "%" + sub + "%")).isZero();
        assertThat(count("outbox", "aggregate_id = ? AND event_type = 'donors.eligibility.changed' "
                + "AND payload ->> 'userId' IS NOT NULL", donor)).isZero();
        assertThat(count("donor", "id = ? AND eligible = false AND next_eligible_date IS NULL", id())).isEqualTo(1);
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
        keycloakDone(sub);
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

    /** The attempt after the deletion runs off the request thread. */
    private void keycloakDone(UUID subject) {
        Awaitility.await().until(() -> pending(subject) == 0);
    }

    private long pending(UUID subject) {
        return count("pending_keycloak_deletion", "user_id = ?", subject);
    }

    private int attempts() {
        return jdbc.sql("SELECT attempts FROM pending_keycloak_deletion WHERE user_id = ?").param(sub)
                .query(Integer.class).single();
    }

    private void makeDue() {
        jdbc.sql("UPDATE pending_keycloak_deletion SET next_attempt_at = now() - INTERVAL '1 second'").update();
    }

    private List<String> keycloakAudit() {
        return jdbc.sql("SELECT field FROM profile_audit WHERE donor_id = ? AND field LIKE 'keycloak%' "
                + "ORDER BY changed_at").param(id()).query(String.class).list();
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
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, donation_id) "
                + "VALUES (?, DATE '2026-06-01', ?)").params(id(), UUID.randomUUID()).update();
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

    /** The token and Admin APIs of Keycloak as ms-donors uses them. An account is a plain donor unless said otherwise. */
    private static final class KeycloakStub {

        static final String TOKEN = "stub-service-token";

        final Set<UUID> deleted = ConcurrentHashMap.newKeySet();
        final Set<UUID> federated = ConcurrentHashMap.newKeySet();
        /** Accounts of the group Keycloak does not let this service account manage. */
        final Set<UUID> unmanageable = ConcurrentHashMap.newKeySet();
        final Map<UUID, List<String>> roles = new ConcurrentHashMap<>();
        /** Which calls answer 500: token, user, roles, delete. */
        final Set<String> failing = ConcurrentHashMap.newKeySet();
        final List<UUID> asked = new CopyOnWriteArrayList<>();
        final List<UUID> deleteCalls = new CopyOnWriteArrayList<>();
        volatile Duration delay = Duration.ZERO;
        private final HttpServer server;

        KeycloakStub() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            server.createContext("/", this::answer);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            deleted.clear();
            federated.clear();
            unmanageable.clear();
            roles.clear();
            failing.clear();
            asked.clear();
            deleteCalls.clear();
            delay = Duration.ZERO;
        }

        private void answer(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (path.equals("/realms/yawar-it/protocol/openid-connect/token")) {
                boolean known = body.contains("client_id=ms-donors") && body.contains("client_secret=it-secret")
                        && body.contains("grant_type=client_credentials");
                respond(exchange, failing.contains("token") ? 500 : known ? 200 : 401,
                        "{\"access_token\":\"" + TOKEN + "\"}");
                return;
            }
            String users = "/admin/realms/yawar-it/users/";
            if (!path.startsWith(users)
                    || !("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{}");
                return;
            }
            UUID account = UUID.fromString(path.substring(users.length(), users.length() + 36));
            asked.add(account);
            boolean delete = exchange.getRequestMethod().equals("DELETE");
            boolean mappings = path.endsWith("/role-mappings/realm/composite");
            if (delete) {
                deleteCalls.add(account);
            }
            if (failing.contains(delete ? "delete" : mappings ? "roles" : "user")) {
                respond(exchange, 500, "{}");
            } else if (deleted.contains(account)) {
                respond(exchange, 404, "{}");
            } else if (delete && unmanageable.contains(account)) {
                respond(exchange, 403, "{}");
            } else if (delete) {
                deleted.add(account);
                respond(exchange, 204, "");
            } else if (mappings) {
                respond(exchange, 200, roles.getOrDefault(account, List.of("donor", "uma_authorization")).stream()
                        .map(role -> "{\"name\":\"" + role + "\"}").collect(Collectors.joining(",", "[", "]")));
            } else {
                respond(exchange, 200, federated.contains(account) ? "{\"federationLink\":\"ad\"}"
                        : "{\"access\":{\"manage\":" + !unmanageable.contains(account) + "}}");
            }
        }

        private static void respond(HttpExchange exchange, int status, String json) throws IOException {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, status == 204 ? -1 : body.length);
            if (status != 204) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        }
    }
}

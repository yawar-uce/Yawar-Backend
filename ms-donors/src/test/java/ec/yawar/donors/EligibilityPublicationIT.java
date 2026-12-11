package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import ec.yawar.donors.application.EligibilityService;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import ec.yawar.donors.infrastructure.scheduling.EligibilityPublicationJob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionOperations;

/**
 * donors.eligibility.changed (ADR-052): the job releases ended deferrals and backfills the donors that never had a
 * snapshot, each one written exactly once, read from the stored columns, in the transaction of the change. Each test
 * uses its own donors and looks only at them: other classes share the database.
 */
class EligibilityPublicationIT extends AbstractDonorsIT {

    private static final String ME = "/api/v1/donors/me";
    private static final String EVENT = "donors.eligibility.changed";

    @Autowired EligibilityPublicationJob job;
    @Autowired EligibilityService eligibility;
    @Autowired DonorRepository donors;
    @Autowired DataSource dataSource;
    @Autowired TransactionOperations tx;

    @Test
    void theJobReleasesEveryDeferralThatHasEndedAndLeavesTheOthers() throws Exception {
        LocalDate today = eligibility.today();
        UUID endedYesterday = deferred(today.minusDays(1));
        UUID endsToday = deferred(today);
        UUID endsTomorrow = deferred(today.plusDays(1));
        long versionBefore = version(endedYesterday);

        job.run();

        for (UUID donor : List.of(endedYesterday, endsToday)) {
            var rows = snapshots(donor);
            assertThat(rows).hasSize(2);
            String released = (String) rows.getLast().get("payload");
            assertThat(rows.getLast().get("aggregate_version")).isEqualTo(versionBefore + 1);
            assertThat(JsonPath.<Boolean>read(released, "$.eligible")).isTrue();
            assertThat(JsonPath.<Object>read(released, "$.nextEligibleDate")).isNull();
            assertThat(stored(donor)).containsEntry("eligible", true).containsEntry("next_eligible_date", null)
                    .containsEntry("version", versionBefore + 1);
        }
        assertThat(version(endedYesterday)).isEqualTo(versionBefore + 1);
        assertThat(snapshots(endsTomorrow)).hasSize(1);
        assertThat(stored(endsTomorrow)).containsEntry("eligible", false).containsEntry("version", versionBefore)
                .containsEntry("next_eligible_date", java.sql.Date.valueOf(today.plusDays(1)));

        job.run();
        job.run(today.plusDays(1));

        assertThat(snapshots(endedYesterday)).hasSize(2);
        assertThat(snapshots(endsToday)).hasSize(2);
        // On the day after, the one that was left is released too, once.
        assertThat(snapshots(endsTomorrow)).hasSize(2);
        assertThat(snapshots(endsTomorrow).getLast().get("aggregate_version")).isEqualTo(versionBefore + 1);
    }

    @Test
    void theJobPublishesTheDonorsThatNeverHadASnapshotOnceAtTheirCurrentVersion() throws Exception {
        UUID plain = unpublished(0);
        UUID older = unpublished(7);
        UUID anonymized = unpublished(3);
        jdbc.sql("UPDATE donor SET anonymized_at = now(), eligible = false WHERE id = ?").param(anonymized).update();

        job.run();
        job.run();

        assertThat(snapshots(plain)).extracting(r -> r.get("aggregate_version")).containsExactly(0L);
        assertThat(snapshots(older)).extracting(r -> r.get("aggregate_version")).containsExactly(7L);
        assertThat(version(older)).isEqualTo(7);
        // The anonymized donor was never known to ms-appointments, and nobody can book as it.
        assertThat(snapshots(anonymized)).isEmpty();
        assertThat(count("donor", "id = ? AND eligibility_published_at IS NOT NULL", plain)).isEqualTo(1);
        String payload = (String) snapshots(older).getFirst().get("payload");
        assertThat(JsonPath.<String>read(payload, "$.userId")).isEqualTo(userOf(older).toString());
        assertThat(JsonPath.<Boolean>read(payload, "$.eligible")).isTrue();
    }

    @Test
    void twoRunsAtTheSameTimeAndBatchesTakenInParallelPublishEachDonorOnce() throws Exception {
        List<UUID> crowd = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            crowd.add(unpublished(0));
        }

        run(List.of(() -> job.run().backfilled(), () -> job.run().backfilled()));

        List<UUID> more = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            more.add(unpublished(0));
        }
        // Without the advisory lock only the row locks keep the batches apart: SKIP LOCKED.
        Callable<Integer> batches = () -> {
            int total = 0;
            int n;
            do {
                n = eligibility.publishUnpublished(eligibility.today(), 4);
                total += n;
            } while (n > 0);
            return total;
        };
        run(List.of(batches, batches, batches, batches));

        for (UUID donor : concat(crowd, more)) {
            assertThat(snapshots(donor)).as("snapshots of %s", donor).hasSize(1);
        }
    }

    @Test
    void aDonorSomeoneElseHoldsIsSkippedAndPublishedByTheNextRun() throws Exception {
        UUID held = unpublished(0);
        UUID free = unpublished(0);

        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT id FROM donor WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, held);
                lock.executeQuery().close();

                job.run();

                assertThat(snapshots(free)).hasSize(1);
                assertThat(snapshots(held)).isEmpty();
            } finally {
                other.rollback();
            }
        }

        job.run();

        assertThat(snapshots(held)).hasSize(1);
        assertThat(snapshots(free)).hasSize(1);
    }

    @Test
    void theReleaseMovesTheVersionSoTheOldETagIsStaleOnce() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        lastDonation(donor, eligibility.today().minusMonths(6));
        save(sub, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        jdbc.sql("UPDATE donor SET eligible = false, next_eligible_date = ? WHERE id = ?")
                .params(eligibility.today().minusDays(1), donor).update();

        job.run();

        save(sub, 1, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isPreconditionFailed());
        mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""));
        save(sub, 2, """
                {"birthDate":"1996-03-14","sex":"MALE","weightKg":80}""").andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"3\""));
    }

    private UUID register(UUID sub) throws Exception {
        String body = mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    private ResultActions save(UUID sub, long version, String body) throws Exception {
        return mvc.perform(put(ME).with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** The snapshots of a donor, oldest version first. */
    private List<Map<String, Object>> snapshots(UUID donor) {
        return jdbc.sql("SELECT aggregate_version, aggregate_type, exchange, routing_key, payload::text AS payload "
                        + "FROM outbox WHERE aggregate_id = ? AND event_type = ? ORDER BY aggregate_version, created_at")
                .params(donor.toString(), EVENT).query().listOfRows();
    }

    private void lastDonation(UUID donor, LocalDate date) {
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, donation_id) VALUES (?, ?, ?)")
                .params(donor, date, UUID.randomUUID()).update();
    }

    /**
     * A donor whose deferral ends on {@code until} and whose first snapshot was published, as registration will do
     * once the use cases publish (this change adds the job and the service only).
     */
    private UUID deferred(LocalDate until) throws Exception {
        UUID donor = register(UUID.randomUUID());
        tx.executeWithoutResult(status -> eligibility.publish(new DonorId(donor)));
        jdbc.sql("UPDATE donor SET eligible = false, next_eligible_date = ? WHERE id = ?").params(until, donor).update();
        return donor;
    }

    /** A donor inserted without the use case, so that its snapshot was never published, at the given version. */
    private UUID unpublished(long version) {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));
        donors.insertIfAbsent(donor);
        jdbc.sql("UPDATE donor SET version = ? WHERE id = ?").params(version, donor.id().value()).update();
        return donor.id().value();
    }

    private UUID userOf(UUID donor) {
        return jdbc.sql("SELECT user_id FROM donor WHERE id = ?").param(donor).query(UUID.class).single();
    }

    private Map<String, Object> stored(UUID donor) {
        return jdbc.sql("SELECT eligible, next_eligible_date, version FROM donor WHERE id = ?").param(donor).query()
                .singleRow();
    }

    private long outboxRows() {
        return jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
    }

    private long version(UUID donor) {
        return jdbc.sql("SELECT version FROM donor WHERE id = ?").param(donor).query(Long.class).single();
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** Runs the calls at the same moment and waits for all of them. */
    private static <T> List<T> run(List<Callable<T>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<T>> running = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> result : running) {
                results.add(result.get());
            }
            return results;
        }
    }
}

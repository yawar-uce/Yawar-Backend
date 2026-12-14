package ec.yawar.donors.infrastructure.scheduling;

import ec.yawar.donors.application.EligibilityService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.function.IntSupplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Job of the eligibility snapshots (hourly once enabled, ADR-052) (ADR-052). It does two things, both idempotent:
 * <ol>
 *   <li><b>Release</b>: a deferral whose date has come (local date, America/Guayaquil) ends: eligible, no date, version
 *       + 1, and the new snapshot is published. Nothing else lifts a deferral, because a date that has passed is
 *       not enough for ms-appointments (ADR-048).</li>
 *   <li><b>Backfill</b>: a donor whose snapshot never reached the outbox (created before YAW-43 or inserted by a
 *       migration) gets it at its current version, with no version change. This is how the donors that already exist
 *       reach ms-appointments.</li>
 * </ol>
 * A session-level advisory lock, held on a dedicated connection for the whole run, lets one replica run at a time
 * (P6); an instance that does not get it returns {@code skipped}. The work is done in batches of {@value #BATCH}, each
 * in its own short transaction with {@code FOR UPDATE SKIP LOCKED}: a donor that a request or the consumer holds is
 * taken by the next run, and even without the lock two runs would never publish a donor twice.
 */
@Component
public class EligibilityPublicationJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "donors-eligibility-publication";
    static final int BATCH = 200;

    private static final Logger log = LoggerFactory.getLogger(EligibilityPublicationJob.class);

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int released, int backfilled, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, 0, true);
    }

    private final DataSource dataSource;
    private final EligibilityService eligibility;

    EligibilityPublicationJob(DataSource dataSource, EligibilityService eligibility) {
        this.dataSource = dataSource;
        this.eligibility = eligibility;
    }

    // "-" disables the trigger (tests call run() themselves). Hourly by default: enabled together with the
    // publication points, after the model shipped with it off.
    @Scheduled(cron = "${yawar.donors.eligibility.job-cron:0 0 * * * *}", zone = "America/Guayaquil")
    void scheduled() {
        try {
            Result result = run();
            if (result.skipped()) {
                log.info("Eligibility publication skipped: another instance holds the lock");
            } else {
                log.info("Eligibility publication released {} deferrals and backfilled {} donors", result.released(),
                        result.backfilled());
            }
        } catch (RuntimeException e) {
            // The exception text may carry values; the type is enough, and the next tick tries again.
            log.error("Eligibility publication failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }

    public Result run() {
        return run(eligibility.today());
    }

    /** @param today the local date the deferrals are compared with */
    public Result run(LocalDate today) {
        try (Connection lockConnection = dataSource.getConnection()) {
            if (!tryLock(lockConnection)) {
                return Result.SKIPPED_RUN;
            }
            try {
                int released = drain(() -> eligibility.releaseEndedDeferrals(today, BATCH));
                int backfilled = drain(() -> eligibility.publishUnpublished(today, BATCH));
                return new Result(released, backfilled, false);
            } finally {
                unlock(lockConnection);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("eligibility publication could not use the database", e);
        }
    }

    private static int drain(IntSupplier batch) {
        int total = 0;
        int n;
        do {
            n = batch.getAsInt();
            total += n;
        } while (n == BATCH);
        return total;
    }

    private static boolean tryLock(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?, 0))")) {
            ps.setString(1, LOCK_NAME);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** A session lock must not return to the pool still held: if unlocking fails the connection is aborted. */
    private static void unlock(Connection c) {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
            ps.setString(1, LOCK_NAME);
            ps.execute();
        } catch (SQLException e) {
            log.error("Could not release the eligibility publication lock; closing its connection", e);
            try {
                c.abort(Runnable::run);
            } catch (SQLException ignored) {
                // the connection is gone, and the lock with it
            }
        }
    }
}

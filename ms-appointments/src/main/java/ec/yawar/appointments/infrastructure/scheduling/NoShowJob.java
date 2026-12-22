package ec.yawar.appointments.infrastructure.scheduling;

import ec.yawar.appointments.application.port.out.AppointmentRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Marks as NO_SHOW the BOOKED appointments whose local date (America/Guayaquil) is before today by the database clock
 * (YAW-240). It runs every hour and at 00:05 local time, shortly after the day turns, and is idempotent: a second run
 * finds nothing left to mark.
 *
 * <p>A session-level advisory lock, held on one dedicated connection for the whole run, lets only one replica run at a
 * time (P6); an instance that does not get it returns {@code skipped}. The work is done in batches of
 * {@value #BATCH} rows, each in its own short transaction on another connection, picked with
 * {@code FOR UPDATE SKIP LOCKED}: a row that intake, a donor or a point close holds at that moment is simply taken
 * by the next run. At the day boundary an intake that already holds the row completes it and the job skips it; when the
 * job commits first, intake sees NO_SHOW and answers 409 (the state is checked before the day). Either way the
 * conditional status check under the row lock picks exactly one.
 *
 * <p>The job does not change {@code slot.booked}: the place stays taken, exactly as for a donor who came, so the
 * count of a slot keeps equalling its non-cancelled appointments. It publishes nothing. After it ran the donor holds
 * no BOOKED appointment, so the RN-02 partial unique index lets them book again.
 */
@Slf4j
@Component
public class NoShowJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "appointments-no-show";
    static final int BATCH = 500;

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int marked, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, true);
    }

    private final DataSource dataSource;
    private final TransactionTemplate tx;
    private final AppointmentRepository appointments;

    NoShowJob(DataSource dataSource, TransactionTemplate tx, AppointmentRepository appointments) {
        this.dataSource = dataSource;
        this.tx = tx;
        this.appointments = appointments;
    }

    // "-" disables a trigger (tests call run() themselves). Two annotations: the hourly sweep and the one just after
    // the local midnight; both use the local zone, so they follow the day that RN-02 counts.
    @Scheduled(cron = "${yawar.appointments.no-show.hourly-cron:0 0 * * * *}", zone = "America/Guayaquil")
    @Scheduled(cron = "${yawar.appointments.no-show.midnight-cron:0 5 0 * * *}", zone = "America/Guayaquil")
    void scheduled() {
        try {
            Result result = run();
            if (result.skipped()) {
                log.info("No-show sweep skipped: another instance holds the lock");
            } else {
                log.info("No-show sweep marked {} appointments", result.marked());
            }
        } catch (RuntimeException e) {
            log.error("No-show sweep failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        try (Connection lockConnection = dataSource.getConnection()) {
            if (!tryLock(lockConnection)) {
                return Result.SKIPPED_RUN;
            }
            try {
                return new Result(markAll(), false);
            } finally {
                unlock(lockConnection);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("no-show sweep could not use the database", e);
        }
    }

    private int markAll() {
        int total = 0;
        int batch;
        do {
            Integer n = tx.execute(status -> appointments.markPastBookedAsNoShow(BATCH));
            batch = n == null ? 0 : n;
            total += batch;
        } while (batch == BATCH);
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
            log.error("Could not release the no-show lock; closing its connection", e);
            try {
                c.abort(Runnable::run);
            } catch (SQLException ignored) {
                // the connection is gone, and the lock with it
            }
        }
    }
}

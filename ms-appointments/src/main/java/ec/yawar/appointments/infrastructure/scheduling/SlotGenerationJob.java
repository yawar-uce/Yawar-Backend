package ec.yawar.appointments.infrastructure.scheduling;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotGenerator;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Generates the slots of the next N days for every point open for booking. Idempotent (existing slots are kept).
 *
 * <p>A session-level advisory lock, held on one dedicated connection for the whole run, lets only one replica run at
 * a time (P6). Each point is generated in its own short transaction on another connection, so a bad point is
 * logged and skipped without aborting the others.
 */
@Slf4j
@Component
public class SlotGenerationJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "appointments-slot-generation";

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int inserted, int failedPoints, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, 0, true);
    }

    private final DataSource dataSource;
    private final TransactionTemplate tx;
    private final DonationPointRepository points;
    private final SlotRepository slots;
    private final SlotGenerator generator;
    private final Clock clock;
    private final int horizonDays;

    SlotGenerationJob(DataSource dataSource, TransactionTemplate tx, DonationPointRepository points,
            SlotRepository slots, SlotGenerator generator, Clock clock,
            @Value("${yawar.appointments.slots.horizon-days:14}") int horizonDays) {
        this.dataSource = dataSource;
        this.tx = tx;
        this.points = points;
        this.slots = slots;
        this.generator = generator;
        this.clock = clock;
        this.horizonDays = horizonDays;
    }

    @Scheduled(fixedDelayString = "${yawar.appointments.slots.interval:PT6H}",
            initialDelayString = "${yawar.appointments.slots.initial-delay:PT30S}")
    void scheduled() {
        try {
            Result result = run();
            if (result.skipped()) {
                log.info("Slot generation skipped: another instance holds the lock");
            } else {
                log.info("Slot generation inserted {} slots; {} points failed", result.inserted(),
                        result.failedPoints());
            }
        } catch (RuntimeException e) {
            log.error("Slot generation failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        try (Connection lockConnection = dataSource.getConnection()) {
            if (!tryLock(lockConnection)) {
                return Result.SKIPPED_RUN;
            }
            try {
                return generateAll();
            } finally {
                unlock(lockConnection);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("slot generation could not use the database", e);
        }
    }

    private Result generateAll() {
        int inserted = 0;
        int failed = 0;
        for (PointId id : points.findOpenForBookingIds(clock.instant())) {
            try {
                // FOR SHARE: an edit of this point (ADR-048, "Editing a point") waits until these slots are
                // committed and then removes the ones its new schedule no longer produces. A plain read could
                // load the old schedule, miss the edit's cleanup and leave slots nothing would ever delete.
                Integer n = tx.execute(status -> points.findByIdForShare(id)
                        .map(point -> generate(point)).orElse(0));
                inserted += n == null ? 0 : n;
            } catch (RuntimeException e) {
                failed++;
                // Identifiers only: no personal data in logs.
                log.error("Slot generation failed for point {}", id, e);
            }
        }
        return new Result(inserted, failed, false);
    }

    private int generate(DonationPoint point) {
        return slots.saveAllIfAbsent(generator.generate(point, horizonDays));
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
            log.error("Could not release the slot generation lock; closing its connection", e);
            try {
                c.abort(Runnable::run);
            } catch (SQLException ignored) {
                // the connection is gone, and the lock with it
            }
        }
    }
}

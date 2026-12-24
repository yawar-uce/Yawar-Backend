package ec.yawar.notifications.infrastructure.scheduling;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs a job on one replica at a time with a PostgreSQL session advisory lock (P6, YAW-DOC-07 §10.1) — what the repo
 * uses instead of ShedLock: no extra table, no lease to tune, and the lock dies with the session if the pod dies.
 * The lock is held on a dedicated connection for the whole run; the work uses other connections and its own short
 * transactions.
 */
@Component
public class AdvisoryLock {

    private static final Logger log = LoggerFactory.getLogger(AdvisoryLock.class);

    private final DataSource dataSource;

    AdvisoryLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** @return the result of the work, or empty when another instance holds the lock (nothing ran) */
    public <T> Optional<T> runExclusively(String lockName, Supplier<T> work) {
        try (Connection lockConnection = dataSource.getConnection()) {
            if (!tryLock(lockConnection, lockName)) {
                return Optional.empty();
            }
            try {
                return Optional.of(work.get());
            } finally {
                unlock(lockConnection, lockName);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("job " + lockName + " could not use the database", e);
        }
    }

    private static boolean tryLock(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_lock(hashtextextended(?, 0))")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /** A session lock must not return to the pool still held: if unlocking fails the connection is aborted. */
    private static void unlock(Connection c, String name) {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
            ps.setString(1, name);
            ps.execute();
        } catch (SQLException e) {
            log.error("Could not release the lock {}; closing its connection", name, e);
            try {
                c.abort(Runnable::run);
            } catch (SQLException ignored) {
                // the connection is gone, and the lock with it
            }
        }
    }
}

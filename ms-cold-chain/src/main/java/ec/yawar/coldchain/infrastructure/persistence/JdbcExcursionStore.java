package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.ExcursionStore;
import ec.yawar.coldchain.domain.ExcursionRule.OpenExcursion;
import ec.yawar.coldchain.domain.ExcursionRule.Sample;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The {@code excursion} table and the readings of a window. The unique index
 * {@code ux_excursion_open_per_fridge} (one OPEN row per fridge) is the only arbiter of the open; the close is a
 * conditional update. No lock is taken: two transactions that see the same fridge cannot both win.
 */
@Repository
class JdbcExcursionStore implements ExcursionStore {

    /** The readings of each window with the fridge and its open excursion, in sensor-time order per fridge. */
    private static final String STATES = """
            SELECT f.id, f.label, f.location_id, f.temp_min, f.temp_max, f.demo, e.started_at AS open_started_at,
                   e.exceeded_at IS NOT NULL AS open_exceeded, rd.ts, rd.temperature
            FROM unnest(?::uuid[], ?::timestamptz[], ?::timestamptz[]) AS w (fridge_id, since, until)
            JOIN fridge f ON f.id = w.fridge_id
            JOIN reading rd ON rd.sensor_id = f.id AND rd.ts >= w.since AND rd.ts <= w.until
            LEFT JOIN excursion e ON e.fridge_id = f.id AND e.status = 'OPEN'
            ORDER BY f.id, rd.ts
            """;

    /**
     * Opens unless an excursion of the fridge is open or ended after this start. A concurrent open that passes the
     * check is stopped by the partial unique index {@code ux_excursion_open_per_fridge}: the conflict is the arbiter.
     */
    private static final String OPEN = """
            INSERT INTO excursion (id, fridge_id, started_at, status)
            SELECT ?, ?, ?, 'OPEN'
            WHERE NOT EXISTS (SELECT 1 FROM excursion x WHERE x.fridge_id = ?
                              AND (x.status = 'OPEN' OR x.ended_at > ?))
            ON CONFLICT (fridge_id) WHERE status = 'OPEN' DO NOTHING
            """;

    private static final String EXCEEDED = """
            UPDATE excursion SET exceeded_at = ?
            WHERE fridge_id = ? AND status = 'OPEN' AND exceeded_at IS NULL AND started_at <= ?
            RETURNING id, started_at
            """;

    /** A reading at the very start does not end the excursion: it has to be after it (the lookback is before it). */
    private static final String CLOSE = """
            UPDATE excursion SET status = 'CLOSED', ended_at = ?
            WHERE fridge_id = ? AND status = 'OPEN' AND started_at < ?
            RETURNING id, started_at, ended_at, exceeded_at IS NOT NULL AS exceeded
            """;

    private static final String EXTREMES = """
            SELECT min(temperature), max(temperature) FROM reading WHERE sensor_id = ? AND ts >= ? AND ts < ?
            """;

    private final JdbcTemplate jdbc;

    JdbcExcursionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<FridgeState> states(Collection<Window> windows) {
        if (windows.isEmpty()) {
            return List.of();
        }
        UUID[] ids = windows.stream().map(Window::fridgeId).toArray(UUID[]::new);
        Timestamp[] since = windows.stream().map(w -> Timestamp.from(w.since())).toArray(Timestamp[]::new);
        Timestamp[] until = windows.stream().map(w -> Timestamp.from(w.until())).toArray(Timestamp[]::new);
        return jdbc.execute((java.sql.Connection connection) -> {
            Array idArray = connection.createArrayOf("uuid", ids);
            Array sinceArray = connection.createArrayOf("timestamptz", since);
            Array untilArray = connection.createArrayOf("timestamptz", until);
            try (var statement = connection.prepareStatement(STATES)) {
                statement.setArray(1, idArray);
                statement.setArray(2, sinceArray);
                statement.setArray(3, untilArray);
                List<FridgeState> states = new ArrayList<>();
                try (var rs = statement.executeQuery()) {
                    UUID current = null;
                    List<Sample> samples = null;
                    String label = null;
                    UUID location = null;
                    double min = 0;
                    double max = 0;
                    boolean demo = false;
                    Optional<OpenExcursion> open = Optional.empty();
                    while (rs.next()) {
                        UUID id = rs.getObject("id", UUID.class);
                        if (!id.equals(current)) {
                            if (current != null) {
                                states.add(new FridgeState(current, label, location, min, max, open, samples, demo));
                            }
                            current = id;
                            samples = new ArrayList<>();
                            label = rs.getString("label");
                            location = rs.getObject("location_id", UUID.class);
                            min = rs.getDouble("temp_min");
                            max = rs.getDouble("temp_max");
                            demo = rs.getBoolean("demo");
                            Timestamp started = rs.getTimestamp("open_started_at");
                            open = started == null ? Optional.empty()
                                    : Optional.of(new OpenExcursion(started.toInstant(), rs.getBoolean("open_exceeded")));
                        }
                        samples.add(new Sample(rs.getTimestamp("ts").toInstant(), rs.getDouble("temperature")));
                    }
                    if (current != null) {
                        states.add(new FridgeState(current, label, location, min, max, open, samples, demo));
                    }
                }
                return states;
            }
        });
    }

    @Override
    public boolean open(UUID id, UUID fridgeId, Instant startedAt) {
        Timestamp started = Timestamp.from(startedAt);
        return jdbc.update(OPEN, id, fridgeId, started, fridgeId, started) == 1;
    }

    @Override
    public Optional<Exceeded> markExceeded(UUID fridgeId, Instant at) {
        Timestamp when = Timestamp.from(at);
        List<Exceeded> marked = jdbc.query(EXCEEDED,
                (rs, n) -> new Exceeded(rs.getObject("id", UUID.class), rs.getTimestamp("started_at").toInstant()),
                when, fridgeId, when);
        return marked.isEmpty() ? Optional.empty() : Optional.of(marked.get(0));
    }

    @Override
    public Optional<Closed> close(UUID fridgeId, Instant endedAt) {
        Timestamp ended = Timestamp.from(endedAt);
        List<Object[]> closed = jdbc.query(CLOSE, (rs, n) -> new Object[] {rs.getObject("id", UUID.class),
                rs.getTimestamp("started_at").toInstant(), rs.getTimestamp("ended_at").toInstant(),
                rs.getBoolean("exceeded")}, ended, fridgeId, ended);
        if (closed.isEmpty()) {
            return Optional.empty();
        }
        UUID id = (UUID) closed.get(0)[0];
        Instant started = (Instant) closed.get(0)[1];
        Instant end = (Instant) closed.get(0)[2];
        Double[] extremes = jdbc.query(EXTREMES, rs -> {
            rs.next();
            return new Double[] {(Double) rs.getObject(1), (Double) rs.getObject(2)};
        }, fridgeId, Timestamp.from(started), Timestamp.from(end));
        return Optional.of(new Closed(id, started, end, (Boolean) closed.get(0)[3], extremes[0], extremes[1]));
    }
}

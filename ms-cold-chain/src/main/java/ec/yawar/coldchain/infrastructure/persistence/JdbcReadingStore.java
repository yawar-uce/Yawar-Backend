package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.ReadingStore;
import ec.yawar.coldchain.domain.Reading;
import java.sql.Array;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The hypertable {@code reading}. One statement inserts the whole batch; {@code ON CONFLICT DO NOTHING} on the primary
 * key {@code (sensor_id, ts)} is the arbiter, so a reading that is already there (redelivery, replay, a duplicate
 * inside the batch) is neither an error nor a second row, and {@code RETURNING} reports only the new ones. In the same
 * transaction the newest of the stored readings of each registered fridge is kept in {@code fridge_last_reading} (YAW-244),
 * so the dashboard reads one row per fridge instead of probing the hypertable.
 */
@Repository
class JdbcReadingStore implements ReadingStore {

    private static final String INSERT = """
            INSERT INTO reading (sensor_id, ts, temperature)
            SELECT * FROM unnest(?::uuid[], ?::timestamptz[], ?::float8[])
            ON CONFLICT DO NOTHING
            RETURNING sensor_id, ts, temperature
            """;

    /**
     * The newest new reading of each registered fridge becomes its last reading, unless the stored one is newer (a
     * late or replayed reading never moves it back). Sorted by fridge so that two transactions touching the same fridges
     * lock the rows in the same order. A reading of an unregistered sensor (policy STORE) has no row: it appears with
     * the first reading after the fridge is registered.
     */
    private static final String LAST = """
            INSERT INTO fridge_last_reading (fridge_id, ts, temperature)
            SELECT l.fridge_id, l.ts, l.temperature
            FROM (SELECT DISTINCT ON (u.fridge_id) u.fridge_id, u.ts, u.temperature
                  FROM unnest(?::uuid[], ?::timestamptz[], ?::float8[]) AS u (fridge_id, ts, temperature)
                  ORDER BY u.fridge_id, u.ts DESC) l
            JOIN fridge f ON f.id = l.fridge_id
            ORDER BY l.fridge_id
            ON CONFLICT (fridge_id) DO UPDATE SET ts = EXCLUDED.ts, temperature = EXCLUDED.temperature
            WHERE fridge_last_reading.ts < EXCLUDED.ts
            """;

    private final JdbcTemplate jdbc;

    JdbcReadingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Reading> insertNew(Collection<Reading> readings) {
        if (readings.isEmpty()) {
            return List.of();
        }
        UUID[] fridges = new UUID[readings.size()];
        Timestamp[] times = new Timestamp[readings.size()];
        Double[] temperatures = new Double[readings.size()];
        int i = 0;
        for (Reading r : readings) {
            fridges[i] = r.fridgeId();
            times[i] = Timestamp.from(r.measuredAt());
            temperatures[i] = r.temperature();
            i++;
        }
        return jdbc.execute((java.sql.Connection connection) -> {
            Array fridgeArray = connection.createArrayOf("uuid", fridges);
            Array timeArray = connection.createArrayOf("timestamptz", times);
            Array temperatureArray = connection.createArrayOf("float8", temperatures);
            try (var statement = connection.prepareStatement(INSERT)) {
                statement.setArray(1, fridgeArray);
                statement.setArray(2, timeArray);
                statement.setArray(3, temperatureArray);
                List<Reading> inserted = new ArrayList<>();
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        inserted.add(new Reading(rows.getObject(1, UUID.class),
                                rows.getTimestamp(2).toInstant(), rows.getDouble(3)));
                    }
                }
                if (!inserted.isEmpty()) {
                    updateLastReadings(connection, inserted);
                }
                return inserted;
            }
        });
    }

    private static void updateLastReadings(java.sql.Connection connection, List<Reading> inserted) throws java.sql.SQLException {
        UUID[] fridges = new UUID[inserted.size()];
        Timestamp[] times = new Timestamp[inserted.size()];
        Double[] temperatures = new Double[inserted.size()];
        for (int i = 0; i < fridges.length; i++) {
            Reading r = inserted.get(i);
            fridges[i] = r.fridgeId();
            times[i] = Timestamp.from(r.measuredAt());
            temperatures[i] = r.temperature();
        }
        try (var statement = connection.prepareStatement(LAST)) {
            statement.setArray(1, connection.createArrayOf("uuid", fridges));
            statement.setArray(2, connection.createArrayOf("timestamptz", times));
            statement.setArray(3, connection.createArrayOf("float8", temperatures));
            statement.executeUpdate();
        }
    }

    @Override
    public Set<UUID> registeredFridges(Collection<UUID> fridgeIds) {
        if (fridgeIds.isEmpty()) {
            return Set.of();
        }
        return jdbc.execute((java.sql.Connection connection) -> {
            Array ids = connection.createArrayOf("uuid", fridgeIds.toArray(UUID[]::new));
            try (var statement = connection.prepareStatement("SELECT id FROM fridge WHERE id = ANY(?)")) {
                statement.setArray(1, ids);
                Set<UUID> found = new HashSet<>();
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        found.add(rows.getObject(1, UUID.class));
                    }
                }
                return found;
            }
        });
    }
}

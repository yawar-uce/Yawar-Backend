package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.FridgeErrors.DuplicateFridgeException;
import ec.yawar.coldchain.application.FridgeErrors.IdempotencyKeyReusedException;
import ec.yawar.coldchain.application.FridgeRepository;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.TemperatureRange;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The {@code fridge} table. The database arbitrates registration: {@code ON CONFLICT DO NOTHING} on the unique key and
 * the unique label of a location, so two identical requests in parallel store one fridge, and the loser reads it.
 */
@Repository
class JdbcFridgeRepository implements FridgeRepository {

    private static final String INSERT = """
            INSERT INTO fridge (id, label, location_id, component, temp_min, temp_max, idempotency_key)
            VALUES (:id, :label, :location, :component, :min, :max, :key)
            ON CONFLICT DO NOTHING
            RETURNING created_at
            """;
    private static final String COLUMNS = "id, label, location_id, component, temp_min, temp_max, created_at";

    private final JdbcClient jdbc;

    JdbcFridgeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Registration register(Fridge fridge, String idempotencyKey) {
        Optional<java.sql.Timestamp> created = jdbc.sql(INSERT)
                .param("id", fridge.id()).param("label", fridge.label()).param("location", fridge.locationId())
                .param("component", fridge.component().name()).param("min", fridge.range().min())
                .param("max", fridge.range().max()).param("key", idempotencyKey)
                .query(java.sql.Timestamp.class).optional();
        if (created.isPresent()) {
            return new Registration(fridge, created.get().toInstant(), true);
        }
        // Nothing inserted: the key already registered a fridge (a retry) or the label is taken in the location.
        Optional<Stored> byKey = jdbc.sql("SELECT " + COLUMNS + " FROM fridge WHERE idempotency_key = :key")
                .param("key", idempotencyKey).query(JdbcFridgeRepository::stored).optional();
        if (byKey.isPresent()) {
            if (!byKey.get().fridge().sameDefinitionAs(fridge)) {
                throw new IdempotencyKeyReusedException();
            }
            return new Registration(byKey.get().fridge(), byKey.get().createdAt(), false);
        }
        throw new DuplicateFridgeException();
    }

    @Override
    public FridgePage list(int page, int size) {
        Long total = jdbc.sql("SELECT count(*) FROM fridge").query(Long.class).single();
        List<FridgeSummary> items = jdbc.sql("""
                SELECT f.id, f.label, f.location_id, f.component, f.temp_min, f.temp_max, f.created_at,
                       lr.ts AS last_ts, lr.temperature AS last_temperature
                FROM fridge f
                LEFT JOIN LATERAL (SELECT r.ts, r.temperature FROM reading r WHERE r.sensor_id = f.id
                                   ORDER BY r.ts DESC LIMIT 1) lr ON true
                ORDER BY lower(f.label), f.id
                LIMIT :size OFFSET :offset
                """).param("size", size).param("offset", (long) page * size)
                .query((rs, n) -> {
                    Stored stored = stored(rs, n);
                    java.sql.Timestamp lastTs = rs.getTimestamp("last_ts");
                    LastReading last = lastTs == null ? null
                            : new LastReading(lastTs.toInstant(), rs.getDouble("last_temperature"));
                    return new FridgeSummary(stored.fridge(), stored.createdAt(), last);
                }).list();
        return new FridgePage(items, page, size, total);
    }

    @Override
    public Optional<Fridge> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM fridge WHERE id = :id").param("id", id)
                .query(JdbcFridgeRepository::stored).optional().map(Stored::fridge);
    }

    private record Stored(Fridge fridge, java.time.Instant createdAt) {
    }

    private static Stored stored(ResultSet rs, int row) throws SQLException {
        Fridge fridge = new Fridge(rs.getObject("id", UUID.class), rs.getString("label"),
                rs.getObject("location_id", UUID.class), Component.valueOf(rs.getString("component").toUpperCase()),
                TemperatureRange.of(rs.getDouble("temp_min"), rs.getDouble("temp_max")));
        return new Stored(fridge, rs.getTimestamp("created_at").toInstant());
    }
}

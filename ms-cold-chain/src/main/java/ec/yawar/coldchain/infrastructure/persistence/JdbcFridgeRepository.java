package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.FridgeErrors.DuplicateFridgeException;
import ec.yawar.coldchain.application.FridgeErrors.IdempotencyKeyReusedException;
import ec.yawar.coldchain.application.FridgeRepository;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.TemperatureRange;
import java.sql.ResultSet;
import java.sql.SQLException;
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
            INSERT INTO fridge (id, label, location_id, component, temp_min, temp_max, demo, idempotency_key)
            VALUES (:id, :label, :location, :component, :min, :max, :demo, :key)
            ON CONFLICT DO NOTHING
            RETURNING created_at
            """;
    private static final String COLUMNS = "id, label, location_id, component, temp_min, temp_max, demo, created_at";

    private final JdbcClient jdbc;

    JdbcFridgeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Registration register(Fridge fridge, String idempotencyKey) {
        Optional<java.sql.Timestamp> created = jdbc.sql(INSERT)
                .param("id", fridge.id()).param("label", fridge.label()).param("location", fridge.locationId())
                .param("component", fridge.component().name()).param("min", fridge.range().min())
                .param("max", fridge.range().max()).param("demo", fridge.demo()).param("key", idempotencyKey)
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
    public Optional<Fridge> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM fridge WHERE id = :id").param("id", id)
                .query(JdbcFridgeRepository::stored).optional().map(Stored::fridge);
    }

    private record Stored(Fridge fridge, java.time.Instant createdAt) {
    }

    private static Stored stored(ResultSet rs, int row) throws SQLException {
        Fridge fridge = new Fridge(rs.getObject("id", UUID.class), rs.getString("label"),
                rs.getObject("location_id", UUID.class), Component.valueOf(rs.getString("component").toUpperCase()),
                TemperatureRange.of(rs.getDouble("temp_min"), rs.getDouble("temp_max")), rs.getBoolean("demo"));
        return new Stored(fridge, rs.getTimestamp("created_at").toInstant());
    }
}

package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.application.StockKey;
import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.StockThresholds;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link StockRepository} with plain SQL on the connection of the current transaction (the JPA transaction manager
 * shares it), so the counts see the unit changes the same transaction has flushed.
 */
@Repository
class JdbcStockRepository implements StockRepository {

    private final JdbcClient jdbc;

    JdbcStockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public long countAvailable(StockKey key, Instant now) {
        return jdbc.sql("SELECT count(*) FROM blood_unit WHERE status = 'AVAILABLE' AND bank_id = ? "
                        + "AND blood_type = ? AND component = ? AND expires_at > ?")
                .params(key.bankId(), key.bloodType().name(), key.component().name(), now.atOffset(ZoneOffset.UTC))
                .query(Long.class).single();
    }

    @Override
    @Transactional(readOnly = true)
    public Set<StockKey> knownKeys() {
        List<StockKey> keys = jdbc.sql("SELECT bank_id, blood_type, component FROM blood_unit "
                        + "WHERE blood_type IS NOT NULL AND status IN ('QUARANTINE', 'AVAILABLE', 'RESERVED') "
                        + "UNION SELECT bank_id, blood_type, component FROM stock_alert WHERE critical "
                        + "ORDER BY 1, 2, 3")
                .query((rs, n) -> new StockKey(rs.getObject("bank_id", UUID.class),
                        BloodType.valueOf(rs.getString("blood_type")), Component.valueOf(rs.getString("component"))))
                .list();
        return new LinkedHashSet<>(keys);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public OptionalLong raiseAlert(StockKey key) {
        // One statement: the WHERE of DO UPDATE runs under the row lock, so of several transactions only the one
        // that turns "critical" to true gets a row back.
        Optional<Long> version = jdbc.sql("INSERT INTO stock_alert (bank_id, blood_type, component, critical, version) "
                        + "VALUES (?, ?, ?, true, 1) ON CONFLICT (bank_id, blood_type, component) DO UPDATE SET "
                        + "critical = true, version = stock_alert.version + 1, updated_at = now() "
                        + "WHERE stock_alert.critical = false RETURNING version")
                .params(key.bankId(), key.bloodType().name(), key.component().name())
                .query(Long.class).optional();
        return version.map(OptionalLong::of).orElseGet(OptionalLong::empty);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearAlert(StockKey key) {
        jdbc.sql("UPDATE stock_alert SET critical = false, updated_at = now() "
                        + "WHERE bank_id = ? AND blood_type = ? AND component = ? AND critical")
                .params(key.bankId(), key.bloodType().name(), key.component().name()).update();
    }

    @Override
    @Transactional(readOnly = true)
    public StockThresholds loadThresholds() {
        List<StockThresholds.Rule> rules = jdbc.sql("SELECT bank_id, blood_type, minimum FROM stock_threshold "
                        + "ORDER BY blood_type, bank_id NULLS FIRST")
                .query((rs, n) -> new StockThresholds.Rule(rs.getObject("bank_id", UUID.class),
                        BloodType.valueOf(rs.getString("blood_type")), rs.getInt("minimum")))
                .list();
        return jdbc.sql("SELECT default_minimum, version FROM threshold_config WHERE id = 1")
                .query((rs, n) -> new StockThresholds(rs.getInt("default_minimum"), rules, rs.getLong("version")))
                .single();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StockThresholds replaceThresholds(StockThresholds thresholds, long expectedVersion) {
        // The conditional UPDATE is the optimistic lock of the whole configuration and serializes two administrators.
        Optional<Long> version = jdbc.sql("UPDATE threshold_config SET default_minimum = ?, version = version + 1, "
                        + "updated_at = now() WHERE id = 1 AND version = ? RETURNING version")
                .params(thresholds.defaultMinimum(), expectedVersion).query(Long.class).optional();
        if (version.isEmpty()) {
            throw new StaleThresholdsVersionException();
        }
        jdbc.sql("DELETE FROM stock_threshold").update();
        for (StockThresholds.Rule rule : thresholds.rules()) {
            jdbc.sql("INSERT INTO stock_threshold (bank_id, blood_type, minimum) VALUES (?, ?, ?)")
                    .params(rule.bankId(), rule.bloodType().name(), rule.minimum()).update();
        }
        return new StockThresholds(thresholds.defaultMinimum(), thresholds.rules(), version.get());
    }
}

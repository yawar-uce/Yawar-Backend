package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.application.port.out.InventoryQueries;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.UnitStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link InventoryQueries} with plain SQL: aggregates and pages are what SQL is for, and nothing here needs a managed
 * entity. Every value reaches the statement as a bind parameter; the only text that is concatenated is the fixed
 * condition of each filter that is present.
 */
@Repository
@Transactional(readOnly = true)
class JdbcInventoryQueries implements InventoryQueries {

    private final JdbcClient jdbc;

    JdbcInventoryQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<StockLine> stock(UUID bankId, BloodType bloodType, Component component, Instant now) {
        StringBuilder sql = new StringBuilder("SELECT bank_id, blood_type, component, count(*) AS available, "
                + "min(expires_at) AS earliest FROM blood_unit WHERE status = 'AVAILABLE' AND expires_at > :now");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("now", utc(now));
        if (bankId != null) {
            sql.append(" AND bank_id = :bank");
            params.put("bank", bankId);
        }
        if (bloodType != null) {
            sql.append(" AND blood_type = :bloodType");
            params.put("bloodType", bloodType.name());
        }
        if (component != null) {
            sql.append(" AND component = :component");
            params.put("component", component.name());
        }
        sql.append(" GROUP BY bank_id, blood_type, component ORDER BY bank_id, blood_type, component");
        return jdbc.sql(sql.toString()).params(params)
                .query((rs, n) -> new StockLine(rs.getObject("bank_id", UUID.class),
                        BloodType.valueOf(rs.getString("blood_type")), Component.valueOf(rs.getString("component")),
                        rs.getLong("available"), instant(rs, "earliest")))
                .list();
    }

    @Override
    public Summary summary(UUID bankId, Instant now, Instant expiringBefore) {
        String bank = bankId == null ? "" : " AND bank_id = :bank";
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("now", utc(now));
        params.put("before", utc(expiringBefore));
        if (bankId != null) {
            params.put("bank", bankId);
        }

        Map<BloodType, Long> byType = new EnumMap<>(BloodType.class);
        for (BloodType type : BloodType.values()) {
            byType.put(type, 0L);
        }
        jdbc.sql("SELECT blood_type, count(*) AS n FROM blood_unit WHERE status = 'AVAILABLE' "
                        + "AND expires_at > :now" + bank + " GROUP BY blood_type")
                .params(params)
                .query((rs, n) -> byType.put(BloodType.valueOf(rs.getString("blood_type")), rs.getLong("n")))
                .list();
        List<TypeTotal> totals = new ArrayList<>();
        byType.forEach((type, n) -> totals.add(new TypeTotal(type, n)));

        long[] counts = jdbc.sql("SELECT "
                        + "count(*) FILTER (WHERE status = 'AVAILABLE' AND expires_at > :now) AS available, "
                        + "count(*) FILTER (WHERE status = 'QUARANTINE') AS quarantined, "
                        + "count(*) FILTER (WHERE status = 'RESERVED') AS reserved, "
                        + "count(*) FILTER (WHERE status = 'IN_TRANSIT') AS in_transit, "
                        + "count(*) FILTER (WHERE status = 'AVAILABLE' AND expires_at > :now "
                        + "AND expires_at < :before) AS expiring "
                        + "FROM blood_unit WHERE status IN ('AVAILABLE', 'QUARANTINE', 'RESERVED', 'IN_TRANSIT')"
                        + bank)
                .params(params)
                .query((rs, n) -> new long[] {rs.getLong("available"), rs.getLong("quarantined"),
                        rs.getLong("reserved"), rs.getLong("in_transit"), rs.getLong("expiring")})
                .single();

        List<CriticalStock> critical = jdbc.sql("SELECT bank_id, blood_type, component FROM stock_alert "
                        + "WHERE critical" + bank + " ORDER BY bank_id, blood_type, component")
                .params(bankId == null ? Map.of() : Map.of("bank", bankId))
                .query((rs, n) -> new CriticalStock(rs.getObject("bank_id", UUID.class),
                        BloodType.valueOf(rs.getString("blood_type")), Component.valueOf(rs.getString("component"))))
                .list();

        return new Summary(totals, counts[0], counts[1], counts[2], counts[3], counts[4], expiringBefore, critical);
    }

    @Override
    public UnitPage units(UnitFilter filter, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE true");
        Map<String, Object> params = new LinkedHashMap<>();
        if (filter.bloodType() != null) {
            where.append(" AND blood_type = :bloodType");
            params.put("bloodType", filter.bloodType().name());
        }
        if (filter.component() != null) {
            where.append(" AND component = :component");
            params.put("component", filter.component().name());
        }
        if (filter.status() != null) {
            where.append(" AND status = :status");
            params.put("status", filter.status().name());
        }
        if (filter.bankId() != null) {
            where.append(" AND bank_id = :bank");
            params.put("bank", filter.bankId());
        }
        if (filter.expiringBefore() != null) {
            where.append(" AND expires_at < :before AND status NOT IN ('DELIVERED', 'DISCARDED')");
            params.put("before", utc(filter.expiringBefore()));
        }
        long total = jdbc.sql("SELECT count(*) FROM blood_unit" + where).params(params).query(Long.class).single();
        Map<String, Object> pageParams = new LinkedHashMap<>(params);
        pageParams.put("limit", size);
        pageParams.put("offset", (long) page * size);
        List<BloodUnit> items = jdbc.sql("SELECT * FROM blood_unit" + where
                        + " ORDER BY expires_at, id LIMIT :limit OFFSET :offset")
                .params(pageParams).query((rs, n) -> unit(rs)).list();
        return new UnitPage(items, page, size, total);
    }

    @Override
    public HistoryPage unitHistory(UUID unitId, int page, int size) {
        long total = jdbc.sql("SELECT count(*) FROM unit_status_history WHERE unit_id = :unit")
                .param("unit", unitId).query(Long.class).single();
        List<StatusChangeEntry> items = jdbc.sql("SELECT from_status, to_status, reason, note, actor, changed_at "
                        + "FROM unit_status_history WHERE unit_id = :unit "
                        + "ORDER BY changed_at, id LIMIT :limit OFFSET :offset")
                .param("unit", unitId).param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> {
                    String from = rs.getString("from_status");
                    String reason = rs.getString("reason");
                    return new StatusChangeEntry(from == null ? null : UnitStatus.valueOf(from),
                            UnitStatus.valueOf(rs.getString("to_status")),
                            reason == null ? null : DiscardReason.valueOf(reason), rs.getString("note"),
                            rs.getString("actor"), instant(rs, "changed_at"));
                })
                .list();
        return new HistoryPage(items, page, size, total);
    }

    private static BloodUnit unit(ResultSet rs) throws SQLException {
        String bloodType = rs.getString("blood_type");
        String discardReason = rs.getString("discard_reason");
        return BloodUnit.restore(rs.getObject("id", UUID.class), rs.getObject("donation_id", UUID.class),
                rs.getObject("donor_id", UUID.class), bloodType == null ? null : BloodType.valueOf(bloodType),
                Component.valueOf(rs.getString("component")), instant(rs, "collected_at"), instant(rs, "expires_at"),
                UnitStatus.valueOf(rs.getString("status")), rs.getObject("bank_id", UUID.class),
                rs.getObject("fridge_id", UUID.class), rs.getObject("reservation_id", UUID.class),
                discardReason == null ? null : DiscardReason.valueOf(discardReason), rs.getString("discard_note"),
                rs.getLong("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

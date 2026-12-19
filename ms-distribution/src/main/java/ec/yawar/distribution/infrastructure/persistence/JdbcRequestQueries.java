package ec.yawar.distribution.infrastructure.persistence;

import ec.yawar.distribution.application.port.out.RequestQueries;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.distribution.domain.SagaStep;
import ec.yawar.distribution.domain.StatusChange;
import ec.yawar.distribution.domain.StatusReason;
import ec.yawar.distribution.domain.UnitsOrder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RequestQueries} with plain SQL. Every value reaches the statement as a bind parameter; the only text that is
 * concatenated is the fixed condition of each filter that is present.
 */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcRequestQueries implements RequestQueries {

    private static final String NEWEST_FIRST = " ORDER BY created_at DESC, id";
    private static final String WORK_QUEUE = " ORDER BY CASE priority WHEN 'EMERGENCY' THEN 0 WHEN 'URGENT' THEN 1 "
            + "ELSE 2 END, created_at, id";

    private final JdbcClient jdbc;

    JdbcRequestQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<DistributionRequest> find(UUID id) {
        Map<UUID, List<ReservedUnit>> units = unitsOf(List.of(id));
        return jdbc.sql("SELECT * FROM distribution_request WHERE id = :id").param("id", id)
                .query((rs, n) -> request(rs, units)).optional();
    }

    @Override
    public RequestPage list(Filter filter, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE true");
        Map<String, Object> params = new LinkedHashMap<>();
        if (filter.hospital() != null) {
            where.append(" AND hospital_code = :hospital");
            params.put("hospital", filter.hospital().value());
        }
        if (!filter.statuses().isEmpty()) {
            where.append(" AND status IN (:statuses)");
            params.put("statuses", filter.statuses().stream().map(Enum::name).toList());
        }
        if (filter.priority() != null) {
            where.append(" AND priority = :priority");
            params.put("priority", filter.priority().name());
        }
        long total = jdbc.sql("SELECT count(*) FROM distribution_request" + where).params(params)
                .query(Long.class).single();

        params.put("limit", size);
        params.put("offset", (long) page * size);
        String sql = " FROM distribution_request" + where + (filter.hospital() != null ? NEWEST_FIRST : WORK_QUEUE)
                + " LIMIT :limit OFFSET :offset";
        Map<UUID, List<ReservedUnit>> units =
                unitsOf(jdbc.sql("SELECT id" + sql).params(params).query(UUID.class).list());
        List<DistributionRequest> items = jdbc.sql("SELECT *" + sql).params(params)
                .query((rs, n) -> request(rs, units)).list();
        return new RequestPage(items, page, size, total);
    }

    @Override
    public HistoryPage history(UUID requestId, int page, int size) {
        long total = jdbc.sql("SELECT count(*) FROM request_status_history WHERE request_id = :request")
                .param("request", requestId).query(Long.class).single();
        List<StatusChange> items = jdbc.sql("SELECT from_status, to_status, reason, actor, changed_at "
                        + "FROM request_status_history WHERE request_id = :request ORDER BY id "
                        + "LIMIT :limit OFFSET :offset")
                .param("request", requestId).param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> new StatusChange(optional(rs, "from_status", RequestStatus.class),
                        RequestStatus.valueOf(rs.getString("to_status")), optional(rs, "reason", StatusReason.class),
                        rs.getString("actor"), instant(rs, "changed_at")))
                .list();
        return new HistoryPage(items, page, size, total);
    }

    private Map<UUID, List<ReservedUnit>> unitsOf(List<UUID> requests) {
        Map<UUID, List<ReservedUnit>> units = new HashMap<>();
        if (requests.isEmpty()) {
            return units;
        }
        jdbc.sql("SELECT request_id, unit_id, bank_id, expires_at FROM request_unit WHERE request_id IN (:requests) "
                        + "ORDER BY expires_at, unit_id").param("requests", requests)
                .query(rs -> {
                    units.computeIfAbsent(rs.getObject("request_id", UUID.class), id -> new ArrayList<>())
                            .add(new ReservedUnit(rs.getObject("unit_id", UUID.class),
                                    rs.getObject("bank_id", UUID.class), instant(rs, "expires_at")));
                });
        return units;
    }

    private static DistributionRequest request(ResultSet rs, Map<UUID, List<ReservedUnit>> units)
            throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        return DistributionRequest.restore(new DistributionRequest.Snapshot(id,
                new HospitalCode(rs.getString("hospital_code")),
                new UnitsOrder(BloodType.valueOf(rs.getString("blood_type")),
                        Component.valueOf(rs.getString("component")), rs.getInt("quantity"),
                        Priority.valueOf(rs.getString("priority"))),
                RequestStatus.valueOf(rs.getString("status")), optional(rs, "status_reason", StatusReason.class),
                optional(rs, "pending_step", SagaStep.class), rs.getObject("step_message_id", UUID.class),
                rs.getString("step_actor"), rs.getInt("attempts"), rs.getInt("expiries_in_a_row"),
                rs.getObject("reservation_id", UUID.class), instant(rs, "reserved_until"),
                units.getOrDefault(id, List.of()), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getLong("version")));
    }

    private static <E extends Enum<E>> E optional(ResultSet rs, String column, Class<E> type) throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : Enum.valueOf(type, value);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}

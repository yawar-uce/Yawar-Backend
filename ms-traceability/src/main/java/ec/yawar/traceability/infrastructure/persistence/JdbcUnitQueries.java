package ec.yawar.traceability.infrastructure.persistence;

import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.application.query.UnitQueries;
import ec.yawar.traceability.domain.chain.UnitChain;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link UnitQueries} with plain SQL. Only the fixed condition of each filter that is present is concatenated. */
@Repository
@Transactional(readOnly = true)
class JdbcUnitQueries implements UnitQueries {

    private final JdbcClient jdbc;

    JdbcUnitQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Page<UnitSummary> search(Filter filter, int page, int size) {
        StringBuilder where = new StringBuilder(" FROM unit_trace u WHERE true");
        Map<String, Object> params = new HashMap<>();
        add(where, params, "unit", filter.unitId(), " AND u.unit_id = :unit");
        add(where, params, "donation", filter.donationId(), " AND u.donation_id = :donation");
        add(where, params, "donor", filter.donorId(), " AND u.donor_id = :donor");
        add(where, params, "request", filter.requestId(), " AND EXISTS (SELECT 1 FROM unit_link l "
                + "WHERE l.kind = 'REQUEST' AND l.ref_id = :request AND l.unit_id = u.unit_id)");
        long total = jdbc.sql("SELECT count(*)" + where).params(params).query(Long.class).single();
        params.put("limit", size);
        params.put("offset", (long) page * size);
        List<UnitSummary> items = jdbc.sql("SELECT u.*" + where
                        + " ORDER BY u.last_event_at DESC, u.unit_id LIMIT :limit OFFSET :offset")
                .params(params).query(JdbcUnitQueries::unit).list();
        return new Page<>(items, page, size, total);
    }

    private static void add(StringBuilder where, Map<String, Object> params, String name, UUID value, String condition) {
        if (value != null) {
            where.append(condition);
            params.put(name, value);
        }
    }

    private static UnitSummary unit(ResultSet rs, int row) throws SQLException {
        return new UnitSummary(rs.getObject("unit_id", UUID.class), rs.getObject("donation_id", UUID.class),
                rs.getObject("donor_id", UUID.class), rs.getString("component"), rs.getString("blood_type"),
                UnitChain.State.valueOf(rs.getString("state")), rs.getString("state_reason"),
                rs.getString("hospital_code"), rs.getObject("request_id", UUID.class),
                Arrays.stream((String[]) rs.getArray("missing_links").getArray())
                        .map(UnitChain.MissingLink::valueOf).toList(),
                rs.getObject("last_event_at", OffsetDateTime.class).toInstant());
    }
}

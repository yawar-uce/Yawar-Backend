package ec.yawar.traceability.infrastructure.persistence;

import ec.yawar.traceability.application.chain.ChainStore;
import ec.yawar.traceability.domain.chain.ChainEvent;
import ec.yawar.traceability.domain.chain.Ref;
import ec.yawar.traceability.domain.chain.UnitChain;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@link ChainStore} on PostgreSQL. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcChainStore implements ChainStore {

    /** Refs travel as two array literals: their values are enum names and UUIDs, which need no escaping. */
    private static final String REFS = " unnest(CAST(:kinds AS text[]), CAST(:ids AS uuid[])) AS r(kind, id) ";

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate batch;
    private final ObjectMapper json;

    JdbcChainStore(JdbcClient jdbc, NamedParameterJdbcTemplate batch, ObjectMapper json) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.json = json;
    }

    @Override
    public List<ChainEvent> eventsFrom(long position, int limit) {
        return jdbc.sql("SELECT * FROM event_ledger WHERE position >= :position ORDER BY position LIMIT :limit")
                .param("position", position).param("limit", limit).query(this::event).list();
    }

    @Override
    public List<ChainEvent> eventsAbout(Set<Ref> refs) {
        if (refs.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT * FROM event_ledger WHERE position IN (SELECT e.position FROM event_ref e JOIN" + REFS
                        + "ON e.kind = r.kind AND e.ref_id = r.id)")
                .param("kinds", array(refs, ref -> ref.kind().name())).param("ids", array(refs, Ref::id))
                .query(this::event).list();
    }

    @Override
    public void index(List<ChainEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM event_ref WHERE position BETWEEN :first AND :last")
                .param("first", events.getFirst().position()).param("last", events.getLast().position()).update();
        List<SqlParameterSource> rows = new ArrayList<>();
        events.forEach(event -> event.refs().forEach(ref -> rows.add(new MapSqlParameterSource("position",
                event.position()).addValue("kind", ref.kind().name()).addValue("ref", ref.id()))));
        batch.batchUpdate("INSERT INTO event_ref (kind, ref_id, position) VALUES (:kind, :ref, :position)",
                rows.toArray(SqlParameterSource[]::new));
    }

    @Override
    public Set<UUID> unitsTiedTo(Set<Ref> refs) {
        if (refs.isEmpty()) {
            return new HashSet<>();
        }
        return new HashSet<>(jdbc.sql("SELECT DISTINCT l.unit_id FROM unit_link l JOIN" + REFS
                        + "ON l.kind = r.kind AND l.ref_id = r.id")
                .param("kinds", array(refs, ref -> ref.kind().name())).param("ids", array(refs, Ref::id))
                .query(UUID.class).list());
    }

    @Override
    public void save(Collection<UnitChain> chains) {
        if (chains.isEmpty()) {
            return;
        }
        batch.batchUpdate("""
                INSERT INTO unit_trace (unit_id, donation_id, donor_id, component, blood_type, state, state_reason,
                    hospital_code, request_id, missing_links, last_event_at)
                VALUES (:unit, :donation, :donor, :component, :bloodType, :state, :reason, :hospital, :request,
                    CAST(:missing AS text[]), :latest)
                ON CONFLICT (unit_id) DO UPDATE SET donation_id = excluded.donation_id, donor_id = excluded.donor_id,
                    component = excluded.component, blood_type = excluded.blood_type, state = excluded.state,
                    state_reason = excluded.state_reason, hospital_code = excluded.hospital_code,
                    request_id = excluded.request_id, missing_links = excluded.missing_links,
                    last_event_at = excluded.last_event_at""",
                chains.stream().map(JdbcChainStore::row).toArray(SqlParameterSource[]::new));
        jdbc.sql("DELETE FROM unit_link WHERE unit_id IN (:units)")
                .param("units", chains.stream().map(UnitChain::unitId).toList()).update();
        batch.batchUpdate("INSERT INTO unit_link (kind, ref_id, unit_id) VALUES (:kind, :ref, :unit)",
                chains.stream().flatMap(chain -> chain.links().stream().map(ref -> new MapSqlParameterSource("unit",
                        chain.unitId()).addValue("kind", ref.kind().name()).addValue("ref", ref.id())))
                        .toArray(SqlParameterSource[]::new));
    }

    private static SqlParameterSource row(UnitChain chain) {
        UnitChain.Donation donation = chain.donation();
        UnitChain.Reservation current = chain.current();
        return new MapSqlParameterSource("unit", chain.unitId())
                .addValue("donation", donation == null ? null : donation.donationId())
                .addValue("donor", donation == null ? null : donation.donorId())
                .addValue("component", chain.component())
                .addValue("bloodType", chain.bloodType())
                .addValue("state", chain.state().name())
                .addValue("reason", chain.stateReason())
                .addValue("hospital", current == null ? null : current.hospitalCode())
                .addValue("request", current == null ? null : current.requestId())
                .addValue("missing", array(chain.missingLinks().stream().sorted().toList(), Enum::name))
                .addValue("latest", chain.lastEventAt().atOffset(ZoneOffset.UTC));
    }

    @Override
    public List<UUID> knownUnitsAfter(UUID previous, int limit) {
        return jdbc.sql("SELECT DISTINCT ref_id FROM event_ref WHERE kind = 'UNIT' "
                        + (previous == null ? "" : "AND ref_id > :previous ") + "ORDER BY ref_id LIMIT :limit")
                .params(previous == null ? Map.of("limit", limit) : Map.of("limit", limit, "previous", previous))
                .query(UUID.class).list();
    }

    @Override
    public void forgetUnknownUnits() {
        for (String table : List.of("unit_link", "unit_trace")) {
            jdbc.sql("DELETE FROM " + table + " t WHERE NOT EXISTS (SELECT 1 FROM event_ref e WHERE e.kind = 'UNIT' "
                    + "AND e.ref_id = t.unit_id)").update();
        }
    }

    @Override
    public int version() {
        return jdbc.sql("SELECT version FROM projection_state").query(Integer.class).single();
    }

    @Override
    public void setVersion(int version) {
        jdbc.sql("UPDATE projection_state SET version = :version").param("version", version).update();
    }

    private ChainEvent event(ResultSet rs, int row) throws SQLException {
        return new ChainEvent(rs.getLong("position"), rs.getObject("event_id", UUID.class),
                rs.getString("event_type"), rs.getString("aggregate_id"), rs.getLong("aggregate_version"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(), rs.getString("producer"),
                payload(rs.getString("payload")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payload(String text) {
        JsonNode node = json.readTree(text);
        return node.isObject() ? json.convertValue(node, Map.class) : Map.of();
    }

    private static <T> String array(Collection<T> values, Function<T, Object> element) {
        return values.stream().map(value -> element.apply(value).toString()).collect(Collectors.joining(",", "{", "}"));
    }
}

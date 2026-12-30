package ec.yawar.analytics.infrastructure.clickhouse;

/**
 * The state of every unit, computed from the history whatever the order in which the events arrived.
 *
 * <p>Two kinds of events speak of a unit, and their versions cannot be compared:
 * <ul>
 *   <li>its own events ({@code inventory.unit.*}), whose {@code aggregateVersion} is the version of the unit: the one
 *       with the highest version is its own state;</li>
 *   <li>the events of a reservation that names it ({@code inventory.units.reserved},
 *       {@code inventory.reservation.released}, {@code inventory.dispatch.confirmed},
 *       {@code inventory.units.delivered}), whose {@code aggregateVersion} is the version of the RESERVATION. Inside
 *       one reservation the highest version says how it stands; between the reservations of a unit, the one that
 *       moved last ({@code occurredAt}, then the reservation id) is the one that holds it.</li>
 * </ul>
 * Both are put together with rules that do not look at the arrival order:
 * <ol>
 *   <li>a delivery is final: DELIVERED whatever else is known;</li>
 *   <li>then the end of the unit by itself: EXPIRED or DISCARDED;</li>
 *   <li>then a reservation that holds it (RESERVED or DISPATCHED), unless the unit has an own event that happened
 *       after it: a unit blocked later was taken out of that reservation;</li>
 *   <li>otherwise its own state (AVAILABLE, BLOCKED, REGISTERED); a unit known only by a released reservation is
 *       AVAILABLE with whatever that reservation told of it.</li>
 * </ol>
 * The two clocks compared in rule 3 are those of one service, ms-inventory, and when they tie the reservation wins.
 * Every query reads {@code events FINAL}, so a repeated event counts once.
 */
final class UnitsSql {

    /**
     * A {@code WITH} clause that ends in {@code units}: one row per unit with {@code unit_id}, {@code state},
     * {@code ended_at} (when it was delivered, discarded or expired; 1970 otherwise), {@code blood_type},
     * {@code component}, {@code bank_id} (empty when unknown) and {@code expires_at} (null when unknown).
     *
     * <p>The two sides are put together with UNION ALL and one aggregation, not with a join: the planner of
     * ClickHouse 26.8 does not finish with a FULL JOIN of these subqueries (TOO_MANY_QUERY_PLAN_OPTIMIZATIONS).
     */
    static final String UNITS = """
            WITH
            own AS (
                SELECT
                    JSONExtractString(payload, 'unitId') AS unit_id,
                    argMax(event_type, aggregate_version) AS own_type,
                    argMax(occurred_at, aggregate_version) AS own_at,
                    argMaxIf(JSONExtractString(payload, 'bloodType'), aggregate_version, JSONExtractString(payload, 'bloodType') != '') AS blood_type,
                    argMaxIf(JSONExtractString(payload, 'component'), aggregate_version, JSONExtractString(payload, 'component') != '') AS component,
                    argMaxIf(JSONExtractString(payload, 'bankId'), aggregate_version, JSONExtractString(payload, 'bankId') != '') AS bank_id,
                    argMaxIf(JSONExtractString(payload, 'expiresAt'), aggregate_version, JSONExtractString(payload, 'expiresAt') != '') AS expires_at
                FROM events FINAL
                WHERE event_type IN ('inventory.unit.registered', 'inventory.unit.available', 'inventory.unit.blocked',
                                     'inventory.unit.discarded', 'inventory.unit.expired')
                  AND JSONExtractString(payload, 'unitId') != ''
                GROUP BY unit_id
            ),
            mentions AS (
                SELECT aggregate_id AS reservation_id, aggregate_version AS reservation_version, occurred_at, event_type,
                       JSONExtractString(unit, 'unitId') AS unit_id,
                       JSONExtractString(payload, 'bloodType') AS blood_type,
                       JSONExtractString(payload, 'component') AS component,
                       JSONExtractString(unit, 'bankId') AS bank_id,
                       JSONExtractString(unit, 'expiresAt') AS expires_at
                FROM events FINAL
                ARRAY JOIN JSONExtractArrayRaw(payload, 'units') AS unit
                WHERE event_type = 'inventory.units.reserved'
                UNION ALL
                SELECT aggregate_id, aggregate_version, occurred_at, event_type, unit_id, '', '', '', ''
                FROM events FINAL
                ARRAY JOIN JSONExtract(payload, 'unitIds', 'Array(String)') AS unit_id
                WHERE event_type IN ('inventory.reservation.released', 'inventory.dispatch.confirmed', 'inventory.units.delivered')
            ),
            reservations AS (
                SELECT unit_id, reservation_id,
                       argMax(event_type, reservation_version) AS reservation_type,
                       argMax(occurred_at, reservation_version) AS reservation_at,
                       max(blood_type) AS blood_type, max(component) AS component, max(bank_id) AS bank_id,
                       max(expires_at) AS expires_at,
                       countIf(event_type = 'inventory.units.delivered') > 0 AS delivered,
                       maxIf(occurred_at, event_type = 'inventory.units.delivered') AS delivered_at
                FROM mentions
                WHERE unit_id != ''
                GROUP BY unit_id, reservation_id
            ),
            held AS (
                SELECT unit_id,
                       argMax(reservation_type, (reservation_at, reservation_id)) AS held_type,
                       max(reservation_at) AS held_at,
                       argMaxIf(blood_type, reservation_at, blood_type != '') AS blood_type,
                       argMaxIf(component, reservation_at, component != '') AS component,
                       argMaxIf(bank_id, reservation_at, bank_id != '') AS bank_id,
                       argMaxIf(expires_at, reservation_at, expires_at != '') AS expires_at,
                       max(delivered) AS delivered,
                       max(delivered_at) AS delivered_at
                FROM reservations
                GROUP BY unit_id
            ),
            sides AS (
                SELECT unit_id, 1 AS has_own, own_type, own_at, '' AS held_type, toDateTime64(0, 3, 'UTC') AS held_at,
                       0 AS delivered, toDateTime64(0, 3, 'UTC') AS delivered_at,
                       blood_type, component, bank_id, expires_at, '' AS held_blood_type, '' AS held_component,
                       '' AS held_bank_id, '' AS held_expires_at
                FROM own
                UNION ALL
                SELECT unit_id, 0, '', toDateTime64(0, 3, 'UTC'), held_type, held_at, delivered, delivered_at,
                       '', '', '', '', blood_type, component, bank_id, expires_at
                FROM held
            ),
            joined AS (
                SELECT unit_id, max(has_own) AS has_own, max(own_type) AS own_type, max(own_at) AS own_at,
                       max(held_type) AS held_type, max(held_at) AS held_at, max(delivered) AS delivered,
                       max(delivered_at) AS delivered_at,
                       if(max(blood_type) != '', max(blood_type), max(held_blood_type)) AS blood_type,
                       if(max(component) != '', max(component), max(held_component)) AS component,
                       if(max(bank_id) != '', max(bank_id), max(held_bank_id)) AS bank_id,
                       if(max(expires_at) != '', max(expires_at), max(held_expires_at)) AS expires_text
                FROM sides
                GROUP BY unit_id
            ),
            units AS (
                SELECT
                    unit_id,
                    multiIf(
                        delivered = 1, 'DELIVERED',
                        own_type = 'inventory.unit.expired', 'EXPIRED',
                        own_type = 'inventory.unit.discarded', 'DISCARDED',
                        held_type IN ('inventory.units.reserved', 'inventory.dispatch.confirmed')
                            AND (has_own = 0 OR held_at >= own_at),
                            if(held_type = 'inventory.units.reserved', 'RESERVED', 'DISPATCHED'),
                        own_type = 'inventory.unit.available', 'AVAILABLE',
                        own_type = 'inventory.unit.blocked', 'BLOCKED',
                        own_type = 'inventory.unit.registered', 'REGISTERED',
                        'AVAILABLE') AS state,
                    multiIf(delivered = 1, delivered_at,
                            own_type IN ('inventory.unit.expired', 'inventory.unit.discarded'), own_at,
                            toDateTime64(0, 3, 'UTC')) AS ended_at,
                    blood_type, component, bank_id,
                    parseDateTime64BestEffortOrNull(expires_text, 3, 'UTC') AS expires_at
                FROM joined
            )
            """;

    private UnitsSql() {
    }
}

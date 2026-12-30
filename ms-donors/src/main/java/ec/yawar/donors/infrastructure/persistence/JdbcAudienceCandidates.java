package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.DonorId;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The database decides everything it can see: able to donate, not anonymized, communications in force, the preferred
 * point. The page follows the primary key ({@code id > after ORDER BY id}), so reading the whole audience costs the
 * same per page whatever its size. The blood type is not in the query: it is decrypted here, row by row, and a row is
 * forgotten as soon as it was compared.
 */
@Repository
class JdbcAudienceCandidates implements AudienceCandidates {

    private static final String PAGE = """
            SELECT d.id, d.blood_type, d.blood_type_key_id
            FROM donor d
            WHERE d.eligible
              AND d.anonymized_at IS NULL
              AND d.blood_type IS NOT NULL
              AND (CAST(:after AS uuid) IS NULL OR d.id > :after)
              AND (CAST(:point AS uuid) IS NULL OR d.preferred_point_id = :point)
              AND EXISTS (SELECT 1 FROM consent c
                          WHERE c.donor_id = d.id AND c.purpose = 'COMMUNICATIONS' AND c.revoked_at IS NULL)
            ORDER BY d.id
            LIMIT :limit
            """;

    private final JdbcClient jdbc;
    private final BloodTypeCipher cipher;

    JdbcAudienceCandidates(JdbcClient jdbc, BloodTypeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    private record Row(UUID id, byte[] sealed, String keyId) {
    }

    @Override
    public Page next(BloodType type, UUID pointId, UUID after, int limit) {
        List<Row> rows = jdbc.sql(PAGE)
                .param("after", after, Types.OTHER)
                .param("point", pointId, Types.OTHER)
                .param("limit", limit)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getBytes("blood_type"),
                        rs.getString("blood_type_key_id")))
                .list();
        List<UUID> donors = new ArrayList<>();
        int unreadable = 0;
        for (Row row : rows) {
            try {
                if (cipher.decrypt(new DonorId(row.id()), row.sealed(), row.keyId()) == type) {
                    donors.add(row.id());
                }
            } catch (IllegalStateException | IllegalArgumentException e) {
                // Another key, altered data or a value that is no blood type: this donor cannot be invited, the
                // others can. Nothing of the row is kept, and the exception (it may name a key id) is not logged.
                unreadable++;
            }
        }
        return new Page(List.copyOf(donors), rows.isEmpty() ? null : rows.getLast().id(), rows.size() == limit,
                unreadable);
    }
}

package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.domain.BloodType;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAudienceCandidates implements AudienceCandidates {

    private final JdbcClient jdbc;
    private final BloodTypeCipher cipher;

    JdbcAudienceCandidates(JdbcClient jdbc, BloodTypeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public Page next(BloodType type, UUID pointId, UUID after, int limit) {
        return new Page(List.of(), null, false, 0);
    }
}

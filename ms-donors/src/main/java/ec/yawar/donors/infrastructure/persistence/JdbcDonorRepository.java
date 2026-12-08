package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDonorRepository implements DonorRepository {

    private final JdbcClient jdbc;
    private final BloodTypeCipher cipher;

    JdbcDonorRepository(JdbcClient jdbc, BloodTypeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public boolean insertIfAbsent(Donor donor) {
        BloodType type = donor.bloodType();
        return jdbc.sql("INSERT INTO donor (id, user_id, blood_type, blood_type_key_id, profile_complete, version) "
                        + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (user_id) DO NOTHING")
                .params(donor.id().value(), donor.userId().value(),
                        type == null ? null : cipher.encrypt(donor.id(), type), type == null ? null : cipher.keyId(),
                        donor.profileComplete(), donor.version())
                .update() == 1;
    }

    @Override
    public Optional<Donor> findByUserId(UserId userId) {
        return jdbc.sql("SELECT id, user_id, blood_type, blood_type_key_id, profile_complete, version "
                        + "FROM donor WHERE user_id = ?")
                .param(userId.value())
                .query((rs, n) -> {
                    DonorId id = new DonorId(rs.getObject("id", UUID.class));
                    byte[] sealed = rs.getBytes("blood_type");
                    return new Donor(id, new UserId(rs.getObject("user_id", UUID.class)),
                            sealed == null ? null : cipher.decrypt(id, sealed, rs.getString("blood_type_key_id")),
                            rs.getBoolean("profile_complete"), rs.getLong("version"));
                })
                .optional();
    }
}

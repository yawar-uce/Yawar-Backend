package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Contact;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.PreferredChannel;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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
        ProfileData profile = donor.profile();
        BloodType type = profile.bloodType();
        return jdbc.sql("INSERT INTO donor (id, user_id, blood_type, blood_type_key_id, birth_date, sex, weight, "
                        + "preferred_point_id, phone, telegram_username, preferred_channel, profile_complete, version) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (user_id) DO NOTHING")
                .params(donor.id().value(), donor.userId().value(),
                        type == null ? null : cipher.encrypt(donor.id(), type), type == null ? null : cipher.keyId(),
                        profile.birthDate(), profile.sex() == null ? null : profile.sex().name(), profile.weightKg(),
                        profile.preferredPointId(), profile.contact().phone(), profile.contact().telegramUsername(),
                        channel(profile), donor.profileComplete(), donor.version())
                .update() == 1;
    }

    @Override
    public Optional<Donor> findByUserId(UserId userId) {
        return find(KeyColumn.USER_ID, userId.value());
    }

    @Override
    public Optional<Donor> findById(DonorId id) {
        return find(KeyColumn.ID, id.value());
    }

    @Override
    public Optional<Instant> bloodTypeConfirmedAt(DonorId id) {
        return jdbc.sql("SELECT blood_type_confirmed_at FROM donor WHERE id = ? AND blood_type_confirmed_at IS NOT NULL")
                .param(id.value())
                .query((rs, n) -> rs.getObject("blood_type_confirmed_at", OffsetDateTime.class).toInstant())
                .optional();
    }

    /** The columns a donor is looked up by. An enum, so no other text can ever reach the SQL of {@link #find}. */
    private enum KeyColumn {
        ID("id"),
        USER_ID("user_id");

        private final String sqlName;

        KeyColumn(String sqlName) {
            this.sqlName = sqlName;
        }
    }

    private Optional<Donor> find(KeyColumn column, UUID value) {
        return jdbc.sql("SELECT id, user_id, blood_type, blood_type_key_id, blood_type_confirmed_at, birth_date, sex, "
                        + "weight, preferred_point_id, phone, telegram_username, preferred_channel, version "
                        // An anonymized donor is nobody's profile: no operation reads or changes it (ADR-047).
                        + "FROM donor WHERE " + column.sqlName + " = ? AND anonymized_at IS NULL")
                .param(value)
                .query((rs, n) -> map(rs))
                .optional();
    }

    @Override
    public boolean update(Donor donor, long expectedVersion) {
        ProfileData profile = donor.profile();
        BloodType type = profile.bloodType();
        // coalesce keeps blood_type_confirmed_at as "confirmed since": a correction does not move it.
        return jdbc.sql("UPDATE donor SET blood_type = ?, blood_type_key_id = ?, "
                        + "blood_type_confirmed_at = CASE WHEN ? THEN coalesce(blood_type_confirmed_at, now()) END, "
                        + "birth_date = ?, sex = ?, weight = ?, "
                        + "preferred_point_id = ?, phone = ?, telegram_username = ?, preferred_channel = ?, profile_complete = ?, "
                        + "version = ?, updated_at = now() "
                        + "WHERE id = ? AND version = ?")
                .params(type == null ? null : cipher.encrypt(donor.id(), type), type == null ? null : cipher.keyId(),
                        donor.bloodTypeConfirmed(), profile.birthDate(),
                        profile.sex() == null ? null : profile.sex().name(), profile.weightKg(),
                        profile.preferredPointId(), profile.contact().phone(), profile.contact().telegramUsername(),
                        channel(profile), donor.profileComplete(), donor.version(), donor.id().value(), expectedVersion)
                .update() == 1;
    }

    @Override
    public long lockForChange(DonorId id) {
        return jdbc.sql("SELECT version FROM donor WHERE id = ? FOR NO KEY UPDATE")
                .param(id.value())
                .query(Long.class)
                .single();
    }

    @Override
    public long bumpVersion(DonorId id) {
        return jdbc.sql("UPDATE donor SET version = version + 1, updated_at = now() WHERE id = ? RETURNING version")
                .param(id.value())
                .query(Long.class)
                .single();
    }

    private static String channel(ProfileData profile) {
        PreferredChannel channel = profile.contact().preferredChannel();
        return channel == null ? null : channel.name();
    }

    private Donor map(ResultSet rs) throws SQLException {
        DonorId id = new DonorId(rs.getObject("id", UUID.class));
        byte[] sealed = rs.getBytes("blood_type");
        String sex = rs.getString("sex");
        String channel = rs.getString("preferred_channel");
        ProfileData profile = new ProfileData(rs.getObject("birth_date", LocalDate.class),
                sex == null ? null : Sex.valueOf(sex), rs.getBigDecimal("weight"),
                rs.getObject("preferred_point_id", UUID.class),
                sealed == null ? null : cipher.decrypt(id, sealed, rs.getString("blood_type_key_id")),
                new Contact(rs.getString("phone"), rs.getString("telegram_username"),
                        channel == null ? null : PreferredChannel.valueOf(channel)));
        return new Donor(id, new UserId(rs.getObject("user_id", UUID.class)), profile, rs.getLong("version"),
                rs.getObject("blood_type_confirmed_at") != null);
    }
}

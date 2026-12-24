package ec.yawar.donors;

import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.infrastructure.persistence.SealedBloodTypes;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * What the tests of the audience share (YAW-407). The donors are inserted as rows, with the blood type encrypted as the
 * service stores it, because a test needs thousands of them. The database is shared by every test class, so each test
 * gives its donors a preferred point of its own and asks for that point: nobody else's donors can be in the answer.
 */
abstract class AbstractAudienceIT extends AbstractDonorsIT {

    @Autowired ApplicationContext context;

    /** A donor who may be invited: the type, able to donate, communications allowed, that preferred point. */
    UUID invitable(UUID point, BloodType type) {
        UUID id = donorRow(point, type);
        consent(id, "COMMUNICATIONS");
        return id;
    }

    /** {@code count} donors who may be invited, inserted in batches. */
    List<UUID> invitable(UUID point, BloodType type, int count) {
        List<UUID> ids = new ArrayList<>(count);
        List<Object[]> donors = new ArrayList<>(count);
        List<Object[]> consents = new ArrayList<>(count);
        String keyId = SealedBloodTypes.keyId(context);
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            donors.add(new Object[] {id, UUID.randomUUID(), SealedBloodTypes.seal(context, id, type), keyId, point});
            consents.add(new Object[] {UUID.randomUUID(), id});
        }
        var template = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        template.batchUpdate("INSERT INTO donor (id, user_id, blood_type, blood_type_key_id, preferred_point_id, "
                + "profile_complete, version) VALUES (?, ?, ?, ?, ?, true, 1)", donors);
        template.batchUpdate("INSERT INTO consent (id, donor_id, purpose, policy_version, granted_at) "
                + "VALUES (?, ?, 'COMMUNICATIONS', 'v1', now())", consents);
        return ids;
    }

    /** The donor row alone: no consent yet. */
    UUID donorRow(UUID point, BloodType type) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO donor (id, user_id, blood_type, blood_type_key_id, preferred_point_id, profile_complete, "
                        + "version) VALUES (?, ?, ?, ?, ?, true, 1)")
                .params(id, UUID.randomUUID(), SealedBloodTypes.seal(context, id, type),
                        SealedBloodTypes.keyId(context), point)
                .update();
        return id;
    }

    void consent(UUID donor, String purpose) {
        jdbc.sql("INSERT INTO consent (id, donor_id, purpose, policy_version, granted_at) VALUES (?, ?, ?, 'v1', now())")
                .params(UUID.randomUUID(), donor, purpose).update();
    }

    void revoke(UUID donor, String purpose) {
        jdbc.sql("UPDATE consent SET revoked_at = now() WHERE donor_id = ? AND purpose = ? AND revoked_at IS NULL")
                .params(donor, purpose).update();
    }
}

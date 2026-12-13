package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.domain.DonorId;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * At start-up, tells whether the key of this environment reads the blood types already stored (YAW-245): a database
 * restored with another key would otherwise fail only when each donor opens the profile. Counts only, no data; it does
 * not stop the service. {@code make db-restore} reads this line.
 */
@Component
class BloodTypeKeyCheck implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(BloodTypeKeyCheck.class);
    private static final int SAMPLE = 100;

    private final JdbcClient jdbc;
    private final BloodTypeCipher cipher;

    BloodTypeKeyCheck(JdbcClient jdbc, BloodTypeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Boolean> readable = jdbc.sql("SELECT id, blood_type, blood_type_key_id FROM donor "
                        + "WHERE blood_type IS NOT NULL ORDER BY updated_at DESC LIMIT ?")
                .param(SAMPLE)
                .query((rs, n) -> {
                    try {
                        cipher.decrypt(new DonorId(rs.getObject("id", UUID.class)), rs.getBytes("blood_type"),
                                rs.getString("blood_type_key_id"));
                        return true;
                    } catch (IllegalStateException | IllegalArgumentException e) {
                        return false;
                    }
                })
                .list();
        long unreadable = readable.stream().filter(ok -> !ok).count();
        if (unreadable == 0) {
            LOG.info("blood type key check: {} stored values readable", readable.size());
        } else {
            LOG.error("blood type key check FAILED: {} of {} stored values unreadable with DONORS_BLOOD_TYPE_KEY",
                    unreadable, readable.size());
        }
    }
}

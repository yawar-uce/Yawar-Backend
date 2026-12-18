package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;

/** The rules PostgreSQL keeps whatever the code does (P6: the database arbitrates). */
class RequestSchemaIT extends AbstractDistributionIT {

    /** Null when the row was accepted. */
    private DataAccessException insert(String hospital, String key, int quantity, String status, String step,
            UUID reservation) {
        try {
            jdbc.sql("INSERT INTO distribution_request (id, hospital_code, idempotency_key, blood_type, component, "
                            + "quantity, priority, status, pending_step, step_message_id, reservation_id, created_at, "
                            + "updated_at) VALUES (?, ?, ?, 'O_NEG', 'RBC', ?, 'ROUTINE', ?, ?, ?, ?, ?, ?)")
                    .params(UUID.randomUUID(), hospital, key, quantity, status, step,
                            step == null ? null : UUID.randomUUID(), reservation, NOW.atOffset(ZoneOffset.UTC),
                            NOW.atOffset(ZoneOffset.UTC))
                    .update();
            return null;
        } catch (DataAccessException e) {
            return e;
        }
    }

    @Test
    void theTablesOfTheRequestExist() {
        assertThat(jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()")
                .query(String.class).list()).contains("distribution_request", "request_unit", "request_status_history");
    }

    @Test
    void anIdempotencyKeyIsUsedOncePerHospital() {
        assertThat(insert("quito-hcam", "same-key", 1, "PENDING", null, null)).isNull();
        assertThat(insert("guayaquil-htmc", "same-key", 1, "PENDING", null, null)).isNull();
        assertThat(insert("quito-hcam", "same-key", 1, "PENDING", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReservationBelongsToOneRequest() {
        UUID reservation = UUID.randomUUID();
        assertThat(insert("quito-hcam", "key-a", 1, "PENDING", "RESERVE", reservation)).isNull();
        assertThat(insert("quito-hcam", "key-b", 1, "PENDING", "RESERVE", reservation))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void valuesOutsideTheContractAreRefused() {
        assertThat(insert("Quito HCAM", "key-1", 1, "PENDING", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(insert("quito-hcam", "key-2", 51, "PENDING", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(insert("quito-hcam", "key-3", 1, "LOST", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(insert("quito-hcam", "key-4", 1, "PENDING", "WAIT", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}

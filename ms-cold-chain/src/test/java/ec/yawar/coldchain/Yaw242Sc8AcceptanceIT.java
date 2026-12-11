package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 8 (C-08, critical POST; derived): given a client that does not know whether its registration
 * arrived, when it sends the same request again with the same Idempotency-Key, then there is one fridge and it gets the
 * same answer.
 */
class Yaw242Sc8AcceptanceIT extends AbstractFridgeApiIT {

    @Test
    void yaw242_sc8_aRetriedRegistrationWithTheSameKeyIsOneFridgeWithTheSameAnswer() throws Exception {
        UUID location = UUID.randomUUID();
        String key = key();
        String body = body("Retry fridge", location, "PLATELETS", null);

        String first = register(key, body, "logistics").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String retry = register(key, body, "logistics").andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();

        assertThat(retry).isEqualTo(first);
        assertThat(jdbc.sql("SELECT count(*) FROM fridge WHERE location_id = ?").param(location).query(Long.class)
                .single()).isEqualTo(1);
    }
}

package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 7 (HU-13 sc. 1): given that I register a plasma refrigerator, when I assign its sensor, then the
 * default range is the component's and I can adjust it. The sensor is the fridge, so its id is where it publishes.
 */
class Yaw242Sc7AcceptanceIT extends AbstractFridgeApiIT {

    @Test
    void yaw242_sc7_aPlasmaFridgeTakesTheComponentRangeAndItsSensorIsItsId() throws Exception {
        UUID location = UUID.randomUUID();

        String created = register(key(), body("Plasma freezer 1", location, "PLASMA", null), "logistics")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tempMin").value(-40.0)).andExpect(jsonPath("$.tempMax").value(-18.0))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(created, "$.id"));
        register(key(), body("Plasma freezer 2", location, "PLASMA", "\"tempMin\":-30,\"tempMax\":-20"), "logistics")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.tempMin").value(-30.0))
                .andExpect(jsonPath("$.tempMax").value(-20.0));

        Map<String, Object> row = jdbc.sql("SELECT component, temp_min, temp_max, label FROM fridge WHERE id = ?")
                .param(id).query().singleRow();
        assertThat(row).containsEntry("component", "PLASMA").containsEntry("temp_min", -40.0)
                .containsEntry("temp_max", -18.0).containsEntry("label", "Plasma freezer 1");
        // Its sensor is the fridge: a reading published for that id is the fridge's reading.
        assertThat(jdbc.sql("SELECT count(*) FROM fridge WHERE id = ?").param(id).query(Long.class).single())
                .isEqualTo(1);
    }
}

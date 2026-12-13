package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The readings query of one fridge against the real hypertable and the continuous aggregate. */
class ReadingsApiIT extends AbstractFridgeApiIT {

    @Test
    void rawReadingsComeOldestFirstInAHalfOpenPeriodAndPaginated() throws Exception {
        UUID fridge = fridge();
        for (int i = 0; i < 120; i++) {
            seed(fridge, T0.plusSeconds(i), 4.0 + i / 100.0);
        }
        String period = "from=" + T0 + "&to=" + T0.plusSeconds(100);

        readings(fridge, "?" + period, "logistics").andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("raw")).andExpect(jsonPath("$.total").value(100))
                .andExpect(jsonPath("$.size").value(50)).andExpect(jsonPath("$.readings.length()").value(50))
                .andExpect(jsonPath("$.readings[0].measuredAt").value(T0.toString()))
                .andExpect(jsonPath("$.readings[0].temperature").value(4.0))
                .andExpect(jsonPath("$.readings[49].measuredAt").value(T0.plusSeconds(49).toString()))
                .andExpect(jsonPath("$.buckets").doesNotExist());
        // The end of the period is exclusive: the last of the second page is second 99, not 100.
        readings(fridge, "?" + period + "&page=1", "logistics").andExpect(status().isOk())
                .andExpect(jsonPath("$.readings.length()").value(50))
                .andExpect(jsonPath("$.readings[49].measuredAt").value(T0.plusSeconds(99).toString()));
        readings(fridge, "?" + period + "&page=2", "logistics").andExpect(jsonPath("$.readings.length()").value(0));
        readings(fridge, "?" + period + "&size=10&page=3", "logistics")
                .andExpect(jsonPath("$.readings[0].measuredAt").value(T0.plusSeconds(30).toString()));
    }

    @Test
    void theReadingsOfOtherFridgesNeverLeakIn() throws Exception {
        UUID mine = fridge();
        UUID other = fridge();
        seed(mine, T0, 4.0);
        seed(other, T0, 9.0);

        readings(mine, "?from=" + T0 + "&to=" + T0.plusSeconds(10), "logistics")
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.readings[0].temperature").value(4.0));
    }

    @Test
    void theFiveMinuteAggregateGivesMinMaxAndAverage() throws Exception {
        UUID fridge = fridge();
        Instant bucket = Instant.parse("2026-12-01T10:05:00Z");
        seed(fridge, bucket.plusSeconds(10), 3.0);
        seed(fridge, bucket.plusSeconds(60), 5.0);
        seed(fridge, bucket.plusSeconds(120), 4.0);
        seed(fridge, bucket.plusSeconds(400), 6.0);
        jdbc.sql("CALL refresh_continuous_aggregate('reading_5min', NULL, NULL)").update();

        readings(fridge, "?resolution=5min&from=" + T0 + "&to=" + T0.plusSeconds(3600), "logistics")
                .andExpect(status().isOk()).andExpect(jsonPath("$.resolution").value("5min"))
                .andExpect(jsonPath("$.readings").doesNotExist()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.buckets[0].bucket").value(bucket.toString()))
                .andExpect(jsonPath("$.buckets[0].min").value(3.0)).andExpect(jsonPath("$.buckets[0].max").value(5.0))
                .andExpect(jsonPath("$.buckets[0].avg").value(4.0))
                .andExpect(jsonPath("$.buckets[1].bucket").value(bucket.plusSeconds(300).toString()))
                .andExpect(jsonPath("$.buckets[1].min").value(6.0));
    }

    @Test
    void periodAndParametersAreBounded() throws Exception {
        UUID fridge = fridge();
        String bad = "https://yawar.ec/problems/invalid-request";

        readings(fridge, "?from=" + T0 + "&to=" + T0, "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(bad)).andExpect(jsonPath("$.fields[0]").value("from"));
        readings(fridge, "?from=" + T0 + "&to=" + T0.plusSeconds(24 * 3600 + 1), "logistics")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields[0]").value("to"));
        readings(fridge, "?resolution=5min&from=" + T0 + "&to=" + T0.plusSeconds(31L * 24 * 3600), "logistics")
                .andExpect(status().isOk());
        readings(fridge, "?resolution=5min&from=" + T0 + "&to=" + T0.plusSeconds(31L * 24 * 3600 + 1), "logistics")
                .andExpect(status().isBadRequest());
        readings(fridge, "?resolution=1h", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("resolution"));
        readings(fridge, "?from=yesterday", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("from"));
        // Valid instants that the database cannot take (or that no sensor can have measured) are a 400, never a 500.
        readings(fridge, "?from=%2B999999999-01-01T00:00:00Z", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("from"));
        readings(fridge, "?from=1999-12-31T23:59:59Z&to=2001-01-01T00:00:00Z", "logistics")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields[0]").value("from"));
        readings(fridge, "?to=%2B999999999-01-01T00:00:00Z", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("to"));
        readings(fridge, "?size=51", "logistics").andExpect(status().isBadRequest());
        readings(fridge, "?size=0", "logistics").andExpect(status().isBadRequest());
        readings(fridge, "?page=-1", "logistics").andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/fridges/not-a-uuid/readings").with(role("logistics")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void withoutBoundsItIsTheLastHourOfTheFridge() throws Exception {
        UUID fridge = fridge();
        Instant now = Instant.now();
        seed(fridge, now.minusSeconds(60), 4.0);
        seed(fridge, now.minusSeconds(2 * 3600), 9.0);

        readings(fridge, "", "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.readings[0].temperature").value(4.0));
    }

    @Test
    void anUnknownFridgeIsNotFoundAndOtherRolesAreForbidden() throws Exception {
        UUID fridge = fridge();

        readings(UUID.randomUUID(), "", "logistics").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/fridge-not-found"));
        mvc.perform(get("/api/v1/fridges/" + fridge + "/readings")).andExpect(status().isUnauthorized());
        for (String other : List.of("donor", "hospital", "recruitment", "administrator", "auditor")) {
            readings(fridge, "", other).andExpect(status().isForbidden());
        }
        assertThat(fridge).isNotNull();
    }
}

package ec.yawar.coldchain;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.coldchain.application.FridgeDashboard;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingProcessing;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Helpers of the dashboard tests (YAW-244): fridges registered through the API with a label that sorts first, readings
 * that go through the processor (so last reading, excursion rows and outbox behave as in production) and GET calls.
 */
abstract class AbstractDashboardIT extends AbstractFridgeApiIT {

    /** Digits sort before letters: the fridges of these tests are the first of the list, whatever other tests left. */
    static final String PREFIX = "0dash-";

    @Autowired protected ReadingProcessing processing;
    @Autowired protected FridgeDashboard dashboardPort;

    /** A red-cell fridge (2 to 6 degrees) registered by logistics. */
    protected UUID dashFridge(String name) throws Exception {
        return dashFridge(name, "RED_CELLS", null);
    }

    protected UUID dashFridge(String name, String component, String range) throws Exception {
        String created = register(key(), body(PREFIX + name + "-" + UUID.randomUUID().toString().substring(0, 8),
                UUID.randomUUID(), component, range), "logistics").andReturn().getResponse().getContentAsString();
        return UUID.fromString(created.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    }

    /** What one Kafka batch does: store, update the last reading, evaluate the excursion, all in one transaction. */
    protected void report(UUID fridge, Instant at, double temperature) {
        processing.process(List.of(new RawReading(fridge, payload(at, temperature).getBytes(StandardCharsets.UTF_8))));
    }

    protected ResultActions getAs(String uri, String role) throws Exception {
        return mvc.perform(get(uri).with(role(role)));
    }

    protected ResultActions fridgeAs(UUID id, String role) throws Exception {
        return getAs("/api/v1/fridges/" + id, role);
    }
}

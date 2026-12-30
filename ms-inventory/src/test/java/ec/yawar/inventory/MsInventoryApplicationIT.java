package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;

/** The service starts against a real PostgreSQL and RabbitMQ: migrations, topology, probes and the contract. */
class MsInventoryApplicationIT extends AbstractInventoryIT {

    @Autowired AmqpAdmin admin;
    @Autowired HealthEndpoint health;
    @Autowired HealthEndpointGroups healthGroups;

    @Test
    void flywayCreatedTheTablesOfTheServiceAndOfThePlatform() {
        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list();

        assertThat(tables).contains("blood_unit", "reservation", "stock_alert", "stock_threshold",
                "threshold_config", "outbox", "inbox");
    }

    @Test
    void theQueuesExistWithTheirRetryAndDeadLetterQueues() {
        for (String queue : List.of("inventory.events", "inventory.commands")) {
            assertThat(admin.getQueueInfo(queue)).as(queue).isNotNull();
            assertThat(admin.getQueueInfo(queue + ".retry")).as(queue + ".retry").isNotNull();
            assertThat(admin.getQueueInfo(queue + ".dlq")).as(queue + ".dlq").isNotNull();
        }
    }

    /** RabbitMQ down delays the events, it does not stop the API (ADR-048); the general health still reports it. */
    @Test
    void theDatabaseDecidesWhetherItIsReadyAndTheBrokerDoesNot() {
        assertThat(healthGroups.get("ready").isMember("db")).as("db in the group ready").isTrue();
        assertThat(healthGroups.get("ready").isMember("rabbit")).as("rabbit in the group ready").isFalse();
        assertThat(health.healthForPath("rabbit")).as("rabbit in the general health").isNotNull();
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void theGeneratedContractListsTheOperationsOfTheService() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/stock'].get.operationId").value("getStock"))
                .andExpect(jsonPath("$.paths['/api/v1/stock/summary'].get.operationId").value("getStockSummary"))
                .andExpect(jsonPath("$.paths['/api/v1/units'].get.operationId").value("listUnits"))
                .andExpect(jsonPath("$.paths['/api/v1/units/{id}'].get.operationId").value("getUnit"))
                .andExpect(jsonPath("$.paths['/api/v1/units/{id}/state'].patch.operationId").value("changeUnitState"))
                .andExpect(jsonPath("$.paths['/api/v1/units/{id}/release'].post.operationId").value("releaseUnit"))
                .andExpect(jsonPath("$.paths['/api/v1/thresholds'].get.operationId").value("getThresholds"))
                .andExpect(jsonPath("$.paths['/api/v1/thresholds'].put.operationId").value("replaceThresholds"))
                .andExpect(jsonPath("$.components.schemas.Unit").exists())
                .andExpect(jsonPath("$.components.schemas.UnitPage").exists())
                .andExpect(jsonPath("$.components.schemas.Stock").exists())
                .andExpect(jsonPath("$.components.schemas.StockSummary").exists())
                .andExpect(jsonPath("$.components.schemas.Thresholds").exists())
                .andExpect(jsonPath("$.components.schemas.ThresholdsRequest").exists())
                .andExpect(jsonPath("$.components.schemas.Problem").exists());
    }

    @Test
    void anUnknownPathInsideTheApiIsDenied() throws Exception {
        // Denied before it is looked up: everything that is not listed answers 403 to a signed-in caller.
        mvc.perform(get("/api/v1/nothing").with(logistics())).andExpect(status().isForbidden());
    }
}

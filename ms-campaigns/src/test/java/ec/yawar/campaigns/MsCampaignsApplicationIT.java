package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.mongo.MongoOutbox;
import ec.yawar.platform.mongo.MongoPlatformIndexes;
import ec.yawar.platform.outbox.Outbox;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.transaction.PlatformTransactionManager;

/** The service starts against a real MongoDB and RabbitMQ: the platform on MongoDB, the probes and the closed door. */
class MsCampaignsApplicationIT extends AbstractCampaignsIT {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");

    @Autowired ApplicationContext context;
    @Autowired MeterRegistry meters;

    @Test
    void thePlatformRunsOnMongoAndThereIsNoDataSource() {
        assertThat(context.getBean(Outbox.class)).isExactlyInstanceOf(MongoOutbox.class);
        assertThat(context.getBean(PlatformTransactionManager.class)).isExactlyInstanceOf(MongoTransactionManager.class);
        assertThat(context.getBeanNamesForType(DataSource.class)).as("DataSource beans").isEmpty();
        assertThat(mongo.indexOps(MongoOutbox.COLLECTION).getIndexInfo()).extracting(IndexInfo::getName)
                .contains(MongoPlatformIndexes.OUTBOX_PENDING, MongoPlatformIndexes.OUTBOX_PUBLISHED);
    }

    /**
     * A write to {@code appointments} happens only for a donor a campaign invited: a metric that names the collection
     * would say, within one scrape, that such a donor's event had just arrived (YAW-430).
     */
    @Test
    void noMetricCountsTheCommandsOfTheDatabasePerCollection() {
        mongo.getCollection("appointments").find().first();

        assertThat(meters.find("mongodb.driver.commands").meters())
                .extracting(meter -> meter.getId().getTag("collection")).isEmpty();
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void whatIsNotListedIsDeniedToEveryRole() throws Exception {
        for (String role : ALL_ROLES) {
            // Denied before it is looked up: everything that is not listed answers 403 to a signed-in caller.
            mvc.perform(get("/api/v1/nothing").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/nothing").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(get("/env").with(role(role))).andExpect(status().isForbidden());
        }
    }

    @Test
    void withoutATokenTheApiAnswers401() throws Exception {
        mvc.perform(get("/api/v1/nothing")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/campaigns")).andExpect(status().isUnauthorized());
    }

    @Test
    void theContractIsServedWithItsTitleAndTheKeycloakScheme() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-campaigns API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }
}

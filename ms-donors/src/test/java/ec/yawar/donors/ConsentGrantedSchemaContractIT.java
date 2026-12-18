package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** V-02: the published ConsentGranted message validates against docs/asyncapi/ms-donors.yaml. */
class ConsentGrantedSchemaContractIT extends AbstractDonorsIT {

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;

    @Test
    void contract_consentGrantedPayload_matchesAsyncApi() throws Exception {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        JsonNode channel = asyncApi.at("/channels/consentGranted");
        Queue queue = new Queue("contract-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue)
                .to(new TopicExchange(channel.at("/bindings/amqp/exchange/name").asString(), true, false))
                .with(channel.get("address").asString()));

        UUID sub = UUID.randomUUID();
        String id = JsonPath.read(mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andReturn()
                .getResponse().getContentAsString(), "$.id");
        mvc.perform(post("/api/v1/donors/me/consents").with(donorToken(sub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"COMMUNICATIONS\",\"granted\":true}"))
                .andExpect(status().isOk());

        JsonNode body = eventOf(queue.getName(), id);
        admin.deleteQueue(queue.getName());

        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        List<Error> errors = registry.getSchema(DonorRegisteredSchemaContractIT.messageSchema(asyncApi, "ConsentGranted"))
                .validate(body);
        assertThat(errors).as("message %s", body).isEmpty();
        assertThat(body.at("/payload/purpose").asString()).isEqualTo("COMMUNICATIONS");
        assertThat(body.at("/payload/policyVersion").asString()).isNotBlank();
        assertThat(body.get("eventType").asString()).isEqualTo("donors.consent.granted");
        assertThat(body.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(body.toString()).doesNotContain(sub.toString());
    }

    /** The queue may also get the events of other tests still pending in the outbox. */
    private JsonNode eventOf(String queue, String donorId) {
        Message message;
        while ((message = rabbit.receive(queue, 15_000)) != null) {
            JsonNode body = new ObjectMapper().readTree(message.getBody());
            if (donorId.equals(body.at("/payload/donorId").asString())) {
                return body;
            }
        }
        throw new AssertionError("No ConsentGranted of donor " + donorId + " reached the queue");
    }
}

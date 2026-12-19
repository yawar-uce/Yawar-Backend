package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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

/** V-02: the published ProfileCompleted message validates against docs/asyncapi/ms-donors.yaml. */
class ProfileCompletedSchemaContractIT extends AbstractDonorsIT {

    /**
     * A W3C trace context whose random hexadecimal ids happen to hold the digits of the birth year of this test. The
     * envelope carries the trace id of the request, so the event of this test always holds "1990" outside the payload.
     */
    private static final String BIRTH_DATE = "1990-05-05";
    private static final String SEX = "MALE";
    private static final String TRACEPARENT_WITH_THE_YEAR = "00-19901990199019901990199019901990-1990199019901990-01";

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;

    @Test
    void contract_profileCompletedPayload_matchesAsyncApi() throws Exception {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        JsonNode channel = asyncApi.at("/channels/profileCompleted");
        Queue queue = new Queue("contract-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue)
                .to(new TopicExchange(channel.at("/bindings/amqp/exchange/name").asString(), true, false))
                .with(channel.get("address").asString()));

        UUID sub = UUID.randomUUID();
        String id = JsonPath.read(mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andReturn()
                .getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header("If-Match", "\"0\"")
                        .header("traceparent", TRACEPARENT_WITH_THE_YEAR)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"birthDate\":\"" + BIRTH_DATE + "\",\"sex\":\"" + SEX + "\"}"))
                .andExpect(status().isOk());

        JsonNode body = eventOf(queue.getName(), id);
        admin.deleteQueue(queue.getName());

        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        List<Error> errors = registry.getSchema(DonorRegisteredSchemaContractIT.messageSchema(asyncApi, "ProfileCompleted"))
                .validate(body);
        assertThat(errors).as("message %s", body).isEmpty();
        assertThat(body.get("traceparent").asString()).as("the envelope carries the trace of the request")
                .contains("19901990199019901990199019901990");
        // No personal data (LOPDP). The subject of the token is a UUID, searched in the whole message. The values of the
        // profile are searched in the payload only, and whole: the envelope carries random hexadecimal ids (trace, span)
        // and the payload a timestamp with nanoseconds, where four digits such as "1990" appear by chance.
        assertThat(body.toString()).doesNotContain(sub.toString());
        JsonNode payload = body.get("payload");
        assertThat(payload.propertyNames()).as("fields of the payload").containsExactlyInAnyOrder(
                "donorId", "completedAt", "completedFields");
        assertThat(payload.toString()).as("payload %s", payload).doesNotContain(BIRTH_DATE, SEX);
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
        throw new AssertionError("No ProfileCompleted of donor " + donorId + " reached the queue");
    }
}

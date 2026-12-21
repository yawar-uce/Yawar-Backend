package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02: the OpenAPI document served by the running service is the committed {@code docs/openapi/ms-cold-chain.yaml}.
 * After an intentional API change regenerate it with {@code make contract S=ms-cold-chain CONTRACT_UPDATE=true} (or
 * {@code -Dcontract.update=true}) and commit the diff.
 */
class ColdChainOpenApiContractIT extends AbstractDashboardIT {

    @Test
    void contract_openapi_matchesCommittedSpec() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertThat(response.getStatus()).as("GET /v3/api-docs").isEqualTo(200);
        JsonNode actual = ContractFiles.YAML.readTree(response.getContentAsString());

        if (Boolean.getBoolean("contract.update")) {
            assertThat(System.getenv("CI")).as("-Dcontract.update=true must never run in CI").isNull();
            ContractFiles.write(ContractFiles.OPENAPI, actual);
            return;
        }
        Path generated = Path.of("target", "openapi-actual.yaml");
        ContractFiles.write(generated, actual);
        assertThat(Files.exists(ContractFiles.OPENAPI))
                .as("docs/openapi/ms-cold-chain.yaml is missing: run with -Dcontract.update=true").isTrue();
        // JsonNode equality ignores key order; arrays keep theirs.
        assertThat(actual)
                .as("The served OpenAPI differs from docs/openapi/ms-cold-chain.yaml. The served spec was written "
                        + "to ms-cold-chain/target/openapi-actual.yaml. If the change is intended run: "
                        + "make contract S=ms-cold-chain CONTRACT_UPDATE=true  (or mvn verify -Dcontract.update=true) "
                        + "and commit docs/openapi/ms-cold-chain.yaml.")
                .isEqualTo(ContractFiles.read(ContractFiles.OPENAPI));
    }

    /**
     * The dashboard (YAW-244) is part of the contract: the paths, who may call them (the 401 and 403 answers), the three
     * statuses and the way a problem is reported, read from the committed document and not only compared as a whole.
     */
    @Test
    void contract_dashboard_isDocumentedWithStatusesAndErrors() {
        JsonNode spec = ContractFiles.read(ContractFiles.OPENAPI);

        for (String path : java.util.List.of("/api/v1/fridges", "/api/v1/fridges/summary", "/api/v1/fridges/{id}",
                "/api/v1/fridges/{id}/excursions")) {
            JsonNode get = spec.at("/paths/" + path.replace("/", "~1") + "/get");
            assertThat(get.isMissingNode()).as("GET " + path).isFalse();
            assertThat(get.at("/responses/401").isMissingNode()).as("401 of " + path).isFalse();
            assertThat(get.at("/responses/403").isMissingNode()).as("403 of " + path).isFalse();
        }
        assertThat(spec.at("/paths/~1api~1v1~1fridges~1{id}/get/responses/404").isMissingNode()).isFalse();
        assertThat(spec.at("/paths/~1api~1v1~1fridges/get/responses/400/content/application~1problem+json")
                .isMissingNode()).isFalse();
        java.util.List<String> statuses = new java.util.ArrayList<>();
        spec.at("/components/schemas/FridgeDashboardItem/properties/status/enum").forEach(n -> statuses.add(n.asString()));
        assertThat(statuses).containsExactly("IN_RANGE", "EXCURSION", "NO_DATA");
        assertThat(spec.at("/components/schemas/FridgeOverview/properties/byStatus").isMissingNode()).isFalse();
        assertThat(spec.at("/paths/~1api~1v1~1fridges~1{id}~1excursions/get/responses/404").isMissingNode()).isFalse();
        assertThat(spec.at("/paths/~1api~1v1~1fridges~1{id}~1excursions/get/responses/400/content/application~1problem+json")
                .isMissingNode()).isFalse();
        java.util.List<String> excursionStates = new java.util.ArrayList<>();
        spec.at("/components/schemas/ExcursionItem/properties/status/enum").forEach(n -> excursionStates.add(n.asString()));
        assertThat(excursionStates).containsExactly("OPEN", "CLOSED");
        // YAW-333: a client can always tell a demonstration from a real fridge or excursion.
        for (String schema : java.util.List.of("FridgeDashboardItem", "ExcursionItem")) {
            assertThat(spec.at("/components/schemas/" + schema + "/properties/demo/type").asString())
                    .as("demo of " + schema).isEqualTo("boolean");
            assertThat(spec.at("/components/schemas/" + schema + "/required").valueStream().map(JsonNode::asString))
                    .as("required of " + schema).contains("demo");
        }
    }

    /**
     * What the API really answers validates against the committed schemas, including the responses that carry nulls: a
     * fridge that never reported (no last reading, no open excursion) and one with an open excursion that has not yet
     * exceeded the allowed time. OpenAPI 3.1 has no {@code nullable}, so a schema that did not allow null would reject
     * both and a generated client would fail on them.
     */
    @Test
    void contract_dashboardResponsesWithNulls_validateAgainstTheSpec() throws Exception {
        JsonNode spec = ContractFiles.read(ContractFiles.OPENAPI);
        UUID never = dashFridge("contract-never");
        UUID hot = dashFridge("contract-hot");
        report(hot, Instant.now().minusSeconds(5), 9.0);

        JsonNode silent = ContractFiles.YAML.readTree(fridgeAs(never, "logistics").andReturn().getResponse()
                .getContentAsString());
        JsonNode open = ContractFiles.YAML.readTree(fridgeAs(hot, "logistics").andReturn().getResponse()
                .getContentAsString());
        JsonNode page = ContractFiles.YAML.readTree(getAs("/api/v1/fridges?size=50", "logistics").andReturn()
                .getResponse().getContentAsString());
        // The cases are really the ones with nulls: otherwise this test would prove nothing.
        assertThat(silent.get("lastReading").isNull()).isTrue();
        assertThat(silent.get("openExcursion").isNull()).isTrue();
        assertThat(open.get("lastReading").isObject()).isTrue();
        assertThat(open.at("/openExcursion/exceededAt").isNull()).isTrue();

        assertThat(errors(spec, "FridgeDashboardItem", silent)).as("fridge without readings").isEmpty();
        assertThat(errors(spec, "FridgeDashboardItem", open)).as("fridge with an open excursion").isEmpty();
        assertThat(errors(spec, "FridgePage", page)).as("page of fridges").isEmpty();
        // The history of the fridge with the open excursion: endedAt and exceededAt are null.
        JsonNode history = ContractFiles.YAML.readTree(getAs("/api/v1/fridges/" + hot + "/excursions", "logistics")
                .andReturn().getResponse().getContentAsString());
        assertThat(history.at("/items/0/endedAt").isNull()).isTrue();
        assertThat(history.at("/items/0/exceededAt").isNull()).isTrue();
        assertThat(errors(spec, "ExcursionPage", history)).as("history with an open excursion").isEmpty();
        // And the check is live: a last reading of the wrong type is rejected.
        ObjectNode broken = (ObjectNode) silent.deepCopy();
        broken.put("lastReading", 5);
        assertThat(errors(spec, "FridgeDashboardItem", broken)).isNotEmpty();
    }

    /** Validates {@code body} against a schema of the committed document, with {@code components} for the local refs. */
    static List<Error> errors(JsonNode spec, String schema, JsonNode body) {
        ObjectNode root = ContractFiles.YAML.createObjectNode();
        root.put("$ref", "#/components/schemas/" + schema);
        root.set("components", spec.get("components"));
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(root).validate(body);
    }
}

package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * V-02: {@code docs/openapi/ms-notifications.yaml}, the hand-written contract the web client works from, describes the API
 * this service really serves ({@code /v3/api-docs}). The comparison is structural, because the committed file is
 * written for people (shared parameters and responses, examples, a role table) and the served one is generated: the
 * same paths and methods, and per operation the same operationId, parameters and response codes; and every schema the
 * service serves exists in the file with the same members and the same required ones.
 */
class NotificationsOpenApiContractIT extends ApiIT {

    private static final Path COMMITTED =
            Path.of("..", "docs", "openapi", "ms-notifications.yaml").toAbsolutePath().normalize();
    private static final ObjectMapper YAML = YAMLMapper.builder().build();
    private static final Set<String> METHODS = Set.of("get", "put", "post", "patch", "delete");

    private static JsonNode committed;

    @BeforeAll
    static void readCommitted() throws Exception {
        assertThat(Files.exists(COMMITTED)).as("docs/openapi/ms-notifications.yaml exists").isTrue();
        committed = YAML.readTree(Files.readString(COMMITTED));
    }

    private JsonNode served() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertThat(response.getStatus()).as("GET /v3/api-docs").isEqualTo(200);
        return codec.mapper().readTree(response.getContentAsString());
    }

    @Test
    void contract_everyOperationIsServedAndDocumented() throws Exception {
        assertThat(operations(served())).isNotEmpty().isEqualTo(operations(committed));
    }

    @Test
    void contract_everyOperation_hasTheSameIdParametersAndResponseCodes() throws Exception {
        JsonNode served = served();
        for (String operation : operations(served)) {
            String[] parts = operation.split(" ");
            JsonNode actual = served.path("paths").path(parts[1]).path(parts[0]);
            JsonNode documented = committed.path("paths").path(parts[1]).path(parts[0]);

            assertThat(documented.path("operationId").asString()).as("operationId of %s", operation)
                    .isEqualTo(actual.path("operationId").asString());
            assertThat(names(documented.path("responses"))).as("response codes of %s", operation)
                    .isEqualTo(names(actual.path("responses")));
            assertThat(parameters(committed, documented)).as("parameters of %s", operation)
                    .isEqualTo(parameters(served, actual));
            assertThat(documented.has("requestBody")).as("request body of %s", operation)
                    .isEqualTo(actual.has("requestBody"));
        }
    }

    @Test
    void contract_everyServedSchema_isDocumentedWithTheSameMembers() throws Exception {
        JsonNode actual = served().path("components").path("schemas");
        JsonNode documented = committed.path("components").path("schemas");
        assertThat(names(actual)).isNotEmpty();

        for (String name : names(actual)) {
            assertThat(documented.has(name)).as("schema %s is documented", name).isTrue();
            assertThat(names(documented.path(name).path("properties"))).as("members of %s", name)
                    .isEqualTo(names(actual.path(name).path("properties")));
            assertThat(texts(documented.path(name).path("required"))).as("required members of %s", name)
                    .isEqualTo(texts(actual.path(name).path("required")));
        }
    }

    @Test
    void contract_enumsHoldTheSameValues() throws Exception {
        JsonNode actual = served().path("components").path("schemas");
        JsonNode documented = committed.path("components").path("schemas");
        for (String[] member : new String[][] {{"Notification", "kind", "NotificationKind"},
                {"Settings", "channel", "Channel"}, {"UpdateSettings", "channel", "Channel"},
                {"Delivery", "kind", "NotificationKind"}, {"Delivery", "channel", "DeliveryChannel"},
                {"Delivery", "status", "DeliveryStatus"}}) {
            assertThat(texts(documented.path(member[2]).path("enum"))).as("%s.%s", member[0], member[1])
                    .isEqualTo(texts(actual.path(member[0]).path("properties").path(member[1]).path("enum")))
                    .isNotEmpty();
        }
        for (String member : List.of("/Settings/properties/effectiveChannel",
                "/ContactRequest/properties/status", "/ContactRequestPage/properties/reachability")) {
            assertThat(texts(documented.at(member + "/enum"))).as(member).isEqualTo(texts(actual.at(member + "/enum")))
                    .isNotEmpty();
        }
    }

    @Test
    void contract_securityScheme_isTheKeycloakBearerToken() throws Exception {
        JsonNode actual = served().path("components").path("securitySchemes").path("keycloak");
        JsonNode documented = committed.path("components").path("securitySchemes").path("keycloak");
        assertThat(documented.path("scheme").asString()).isEqualTo(actual.path("scheme").asString()).isEqualTo("bearer");
        assertThat(names(committed.path("security").path(0))).containsExactly("keycloak");
    }

    /** {@code "get /api/v1/notifications"}, sorted. */
    private static Set<String> operations(JsonNode spec) {
        Set<String> operations = new TreeSet<>();
        for (String path : names(spec.path("paths"))) {
            for (String method : names(spec.path("paths").path(path))) {
                if (METHODS.contains(method)) {
                    operations.add(method + " " + path);
                }
            }
        }
        return operations;
    }

    /** {@code "query:status:false"} per parameter, following a {@code $ref} to the shared parameters. */
    private static Set<String> parameters(JsonNode spec, JsonNode operation) {
        Set<String> parameters = new TreeSet<>();
        for (JsonNode parameter : operation.path("parameters")) {
            JsonNode resolved = parameter.has("$ref")
                    ? spec.at(parameter.path("$ref").asString().substring(1)) : parameter;
            parameters.add(resolved.path("in").asString() + ":" + resolved.path("name").asString() + ":"
                    + resolved.path("required").asBoolean(false));
        }
        return parameters;
    }

    private static Set<String> names(JsonNode object) {
        return new TreeSet<>(object.propertyNames());
    }

    private static Set<String> texts(JsonNode array) {
        Set<String> texts = new TreeSet<>();
        for (JsonNode element : array) {
            texts.add(element.asString());
        }
        return texts;
    }
}

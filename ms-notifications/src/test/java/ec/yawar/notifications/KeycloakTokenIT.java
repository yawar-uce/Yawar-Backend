package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * A real token of Keycloak carries {@code email} and {@code email_verified}. The realm of the test has the scopes that
 * {@code yawar-web} has in deploy/keycloak, read from there: without the scope {@code email} no donor would get a message.
 */
class KeycloakTokenIT extends ApiIT {

    private static final String PASSWORD = "only-for-this-test-1";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @ParameterizedTest
    @ValueSource(strings = {"yawar-dev", "yawar-qa", "yawar-production"})
    void theWebAsksForTheEmailInEveryRealm(String realm) {
        assertThat(scopesOfTheWeb(realm)).contains("email", "roles");
    }

    @Test
    void theAddressOfARealTokenIsKeptOnlyWhenKeycloakVerifiedIt() throws Exception {
        String realm = codec.mapper().writeValueAsString(Map.of("realm", "it", "enabled", true,
                "roles", Map.of("realm", List.of(Map.of("name", "donor"))),
                "clients", List.of(Map.of("clientId", "web", "publicClient", true, "directAccessGrantsEnabled", true,
                        "defaultClientScopes", scopesOfTheWeb("yawar-dev"))),
                "users", List.of(user("verified", true), user("pending", false))));
        try (GenericContainer<?> keycloak = new GenericContainer<>("quay.io/keycloak/keycloak:26.8.2")
                .withCopyToContainer(Transferable.of(realm), "/opt/keycloak/data/import/it-realm.json")
                .withCommand("start-dev", "--import-realm").withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/realms/it").forPort(8080).withStartupTimeout(Duration.ofMinutes(3)))) {
            keycloak.start();
            String url = "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080)
                    + "/realms/it/protocol/openid-connect/";
            NimbusJwtDecoder real = NimbusJwtDecoder.withJwkSetUri(url + "certs").build();
            when(jwtDecoder.decode(anyString())).thenAnswer(call -> real.decode(call.getArgument(0)));

            assertThat(settings(token(url, "verified"), real).path("email").asString())
                    .isEqualTo("verified@example.com");
            assertThat(settings(token(url, "pending"), real).path("email").isNull()).isTrue();
        }
    }

    private JsonNode settings(String token, NimbusJwtDecoder decoder) throws Exception {
        String user = decoder.decode(token).getSubject();
        donors.change(UUID.randomUUID(), r -> r.withEligibility(user, true, 0));
        return json(200, get(BASE + "/settings").header("Authorization", "Bearer " + token), null);
    }

    private static Map<String, Object> user(String name, boolean verified) {
        return Map.of("username", name, "enabled", true, "email", name + "@example.com", "emailVerified", verified,
                "firstName", "Test", "lastName", "Account", "realmRoles", List.of("donor"),
                "credentials", List.of(Map.of("type", "password", "value", PASSWORD, "temporary", false)));
    }

    private String token(String url, String user) throws Exception {
        String form = Map.of("grant_type", "password", "client_id", "web", "username", user, "password", PASSWORD)
                .entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return codec.mapper().readTree(response.body()).path("access_token").asString();
    }

    private static List<String> scopesOfTheWeb(String realm) {
        JsonNode file = YAMLMapper.builder().build().readTree(Path.of("..", "deploy", "keycloak", "realms",
                realm + ".yaml").toFile());
        return file.path("clients").valueStream().filter(c -> "yawar-web".equals(c.path("clientId").asString("")))
                .flatMap(c -> c.path("defaultClientScopes").valueStream()).map(JsonNode::asString).toList();
    }
}

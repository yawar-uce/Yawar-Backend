package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Routes and roles of ms-inventory at the gateway: the same rules as its SecurityConfig and
 * docs/openapi/ms-inventory.yaml. A hospital (and the agent) reads only the aggregated stock; logistics change units;
 * an administrator sets the thresholds; an auditor only reads. Every request that passes reaches the WireMock
 * stand-in, which answers 200 to anything.
 */
class InventoryRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> STAFF = Set.of("logistics", "administrator", "auditor");
    private static final String ID = UUID.randomUUID().toString();
    private static final String STOCK = "/api/v1/stock";
    private static final String UNITS = "/api/v1/units";
    private static final String THRESHOLDS = "/api/v1/thresholds";

    private String token(String... roles) {
        return token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of(roles), 300);
    }

    private WebTestClient.ResponseSpec call(HttpMethod method, String uri, String token) {
        WebTestClient.RequestHeadersSpec<?> spec = client.method(method).uri(uri)
                .header("X-Forwarded-For", randomIp());
        if (token != null) {
            spec = spec.header("Authorization", "Bearer " + token);
        }
        return spec.exchange();
    }

    private void passes(HttpMethod method, String uri, String... roles) {
        INVENTORY.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        INVENTORY.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        INVENTORY.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        INVENTORY.verify(0, anyRequestedFor(anyUrl()));
    }

    /** The roles in {@code allowed} pass and every other role is denied; without a token, 401. */
    private void only(Set<String> allowed, HttpMethod method, String uri) {
        for (String role : ALL_ROLES) {
            if (allowed.contains(role)) {
                passes(method, uri, role);
            } else {
                denied(method, uri, role);
            }
        }
        INVENTORY.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        INVENTORY.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void aggregatedStock_isForHospitalsStaffAndTheAgent() {
        Set<String> readers = Set.of("hospital", "logistics", "administrator", "auditor", "agent");
        only(readers, HttpMethod.GET, STOCK);
        only(readers, HttpMethod.GET, STOCK + "?bloodType=O_NEG&component=RBC");
    }

    @Test
    void summaryUnitsAndThresholds_areReadByStaffOnly() {
        only(STAFF, HttpMethod.GET, STOCK + "/summary");
        only(STAFF, HttpMethod.GET, UNITS + "?status=QUARANTINE&page=0&size=20");
        only(STAFF, HttpMethod.GET, UNITS + "/" + ID);
        only(STAFF, HttpMethod.GET, THRESHOLDS);
    }

    @Test
    void theHistoryOfAUnit_isReadByStaffOnly() {
        only(STAFF, HttpMethod.GET, UNITS + "/" + ID + "/history");
        only(STAFF, HttpMethod.GET, UNITS + "/" + ID + "/history?page=1&size=50");
    }

    @Test
    void units_areChangedByLogisticsOnly() {
        only(Set.of("logistics"), HttpMethod.PATCH, UNITS + "/" + ID + "/state");
        only(Set.of("logistics"), HttpMethod.POST, UNITS + "/" + ID + "/release");
    }

    @Test
    void thresholds_areReplacedByAnAdministratorOnly() {
        only(Set.of("administrator"), HttpMethod.PUT, THRESHOLDS);
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, STOCK);
        denied(HttpMethod.GET, UNITS);
    }

    @Test
    void forwardsTheTokenAndIfMatchUnchanged_withoutStrippingThePrefix() {
        String token = token("logistics");
        String uri = UNITS + "/" + ID + "/state";

        client.method(HttpMethod.PATCH).uri(uri).header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token).header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"status\":\"QUARANTINE\"}")
                .exchange().expectStatus().isOk();

        INVENTORY.verify(1, patchRequestedFor(urlEqualTo(uri))
                .withHeader("Authorization", equalTo("Bearer " + token))
                .withHeader("If-Match", equalTo("\"3\"")));
    }

    @Test
    void pathsThatTheServiceDoesNotExpose_areDenied() {
        denied(HttpMethod.POST, UNITS, "logistics");
        denied(HttpMethod.DELETE, UNITS + "/" + ID, "logistics");
        denied(HttpMethod.PUT, UNITS + "/" + ID + "/state", "logistics");
        denied(HttpMethod.POST, UNITS + "/" + ID + "/history", "logistics");
        denied(HttpMethod.GET, UNITS + "/" + ID + "/history/" + ID, "logistics");
        denied(HttpMethod.POST, STOCK, "administrator");
        denied(HttpMethod.DELETE, THRESHOLDS, "administrator");
        denied(HttpMethod.GET, "/api/v1/reservations", "logistics");
    }

    @Test
    void fallbackOfInventory_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-inventory", token("logistics")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-inventory", null).expectStatus().isUnauthorized();
    }
}

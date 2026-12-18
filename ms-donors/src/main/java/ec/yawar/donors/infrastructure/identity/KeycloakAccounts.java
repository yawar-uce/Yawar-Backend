package ec.yawar.donors.infrastructure.identity;

import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Keycloak Admin API with the service account {@code ms-donors}, which may only view users and manage donor accounts
 * (deploy/keycloak/import.sh). Keycloak is not a Yawar service (C-02): an external adapter with the platform's timeout
 * and circuit breaker, and no retry here (the pending deletion is retried by a schedule). Neither the account, a token
 * nor the secret leaves this class in a message or a log.
 */
@Component
class KeycloakAccounts implements IdentityAccounts {

    private static final String KEYS = "/protocol/openid-connect/certs";
    private static final Set<String> STAFF =
            Set.of("recruitment", "logistics", "hospital", "administrator", "auditor", "agent");

    private final ExternalCallExecutor calls;
    private final RestClient http;
    private final String tokenUrl;
    private final String usersUrl;
    private final String clientId;
    private final String clientSecret;

    KeycloakAccounts(ExternalCallExecutor calls,
                     // The realm as this service reaches it (inside compose and Kubernetes): where its keys come from.
                     @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String keysUrl,
                     @Value("${yawar.donors.keycloak.client-id:ms-donors}") String clientId,
                     @Value("${yawar.donors.keycloak.client-secret}") String clientSecret) {
        if (clientSecret.isBlank()) {
            throw new IllegalStateException("DONORS_KEYCLOAK_CLIENT_SECRET is required");
        }
        if (!keysUrl.endsWith(KEYS) || !keysUrl.contains("/realms/")) {
            throw new IllegalStateException("jwk-set-uri must be <keycloak>/realms/<realm>" + KEYS);
        }
        String realm = keysUrl.substring(0, keysUrl.length() - KEYS.length());
        this.tokenUrl = realm + "/protocol/openid-connect/token";
        this.usersUrl = realm.replace("/realms/", "/admin/realms/") + "/users/";
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.calls = calls;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public boolean mayBeDeleted(UserId account) {
        return check(account, true);
    }

    @Override
    public boolean isDonorAccount(UserId account) {
        return check(account, false);
    }

    private boolean check(UserId account, boolean manageableToo) {
        return call(() -> {
            String bearer = bearer();
            try {
                Map<?, ?> user = get(usersUrl + account.value(), bearer, Map.class);
                // `access` is what Keycloak lets this account do: nothing on staff or directory accounts (ADR-047).
                if (user.get("federationLink") != null || manageableToo
                        && user.get("access") instanceof Map<?, ?> access && Boolean.FALSE.equals(access.get("manage"))) {
                    return false;
                }
                // Effective roles: those given by a group or a composite role count too.
                List<?> mappings = get(usersUrl + account.value() + "/role-mappings/realm/composite", bearer,
                        List.class);
                Set<Object> roles = mappings.stream().map(role -> (Object) ((Map<?, ?>) role).get("name"))
                        .collect(Collectors.toSet());
                return roles.contains("donor") && STAFF.stream().noneMatch(roles::contains);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                    return true;
                }
                throw e;
            }
        });
    }

    @Override
    public void delete(UserId account) {
        call(() -> {
            String bearer = bearer();
            try {
                http.delete().uri(usersUrl + account.value()).headers(h -> h.setBearerAuth(bearer))
                        .retrieve().toBodilessEntity();
            } catch (RestClientResponseException e) {
                if (e.getStatusCode() != HttpStatus.NOT_FOUND) {
                    throw e;
                }
            }
            return true;
        });
    }

    private <T> T call(Supplier<T> action) {
        return calls.call("keycloak", action, failure -> {
            // Only the kind of failure: the client's messages carry the URL, which ends with the account.
            throw new UnavailableException(failure instanceof RestClientResponseException answered
                    ? "HTTP " + answered.getStatusCode().value() : failure.getClass().getSimpleName());
        });
    }

    private String bearer() {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        Map<?, ?> token = http.post().uri(tokenUrl).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                .retrieve().body(Map.class);
        return (String) token.get("access_token");
    }

    private <T> T get(String url, String bearer, Class<T> type) {
        return http.get().uri(url).headers(h -> h.setBearerAuth(bearer)).retrieve().body(type);
    }
}

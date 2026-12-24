package ec.yawar.notifications.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class KeycloakRealmRoleConverterTest {

    private final KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();

    private static Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none").subject("user");
        claims.forEach(builder::claim);
        return builder.build();
    }

    @Test
    void realmRolesBecomeRoleAuthorities() {
        Jwt jwt = jwt(Map.of("realm_access", Map.of("roles", List.of("logistics", "auditor"))));

        assertThat(converter.convert(jwt)).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_logistics", "ROLE_auditor");
    }

    @Test
    void aTokenWithoutRealmRolesHasNoAuthorities() {
        assertThat(converter.convert(jwt(Map.of()))).isEmpty();
        assertThat(converter.convert(jwt(Map.of("realm_access", "not-a-map")))).isEmpty();
        assertThat(converter.convert(jwt(Map.of("realm_access", Map.of("roles", "logistics"))))).isEmpty();
    }

    @Test
    void entriesThatAreNotTextAreIgnored() {
        Jwt jwt = jwt(Map.of("realm_access", Map.of("roles", List.of("hospital", 7))));

        assertThat(converter.convert(jwt)).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_hospital");
    }
}

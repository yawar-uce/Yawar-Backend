package ec.yawar.distribution.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.domain.HospitalCode;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Whose requests the caller may touch. It fails closed: a caller nobody can place is never treated as staff. */
class TokenCallerHospitalTest {

    private final TokenCallerHospital caller = new TokenCallerHospital(hospital -> false);

    private static void signIn(String site, String... roles) {
        Jwt.Builder jwt = Jwt.withTokenValue("token").header("alg", "none").subject("someone");
        if (site != null) {
            jwt.claim("site", site);
        }
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build(),
                Stream.of(roles).map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList()));
    }

    private void assertRefused(HospitalSiteException.Cause cause) {
        assertThatThrownBy(caller::restriction).isInstanceOfSatisfying(HospitalSiteException.class,
                e -> assertThat(e.reason()).isEqualTo(cause));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aHospitalIsRestrictedToItsSiteExactlyAsItComes() {
        signIn("quito-hcam", "hospital");

        assertThat(caller.restriction()).contains(new HospitalCode("quito-hcam"));
        assertThat(caller.required()).isEqualTo(new HospitalCode("quito-hcam"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"logistics", "administrator", "auditor"})
    void theStaffIsNotRestrictedAndItsSiteIsNotRead(String role) {
        signIn("NOT VALID", role);
        assertThat(caller.restriction()).isEmpty();
    }

    @Test
    void aHospitalWithoutAUsableSiteIsRefused() {
        signIn(null, "hospital");
        assertRefused(HospitalSiteException.Cause.MISSING);
        signIn("  ", "hospital");
        assertRefused(HospitalSiteException.Cause.MISSING);
        signIn("Quito-HCAM", "hospital");
        assertRefused(HospitalSiteException.Cause.INVALID);
    }

    @Test
    void aCallerWithoutATokenIsNeverTakenForStaff() {
        assertRefused(HospitalSiteException.Cause.MISSING);
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymous",
                List.of(new SimpleGrantedAuthority("ROLE_logistics"))));
        assertRefused(HospitalSiteException.Cause.MISSING);
    }
}

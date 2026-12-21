package ec.yawar.distribution.infrastructure.security;

import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.application.HospitalSiteException.Cause;
import ec.yawar.distribution.application.port.out.CallerHospital;
import ec.yawar.distribution.domain.HospitalCode;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * {@link CallerHospital} from the claim {@code site} of the Keycloak token, which the realm fills from the attribute
 * {@code physicalDeliveryOfficeName} of the Active Directory. The staff has a site too; it is not read for them.
 */
@Component
class TokenCallerHospital implements CallerHospital {

    static final String CLAIM = "site";
    private static final Set<String> STAFF = Set.of("ROLE_logistics", "ROLE_administrator", "ROLE_auditor");

    @Override
    public HospitalCode required() {
        String site = token().map(token -> token.getToken().getClaimAsString(CLAIM))
                .filter(value -> !value.isBlank()).orElseThrow(() -> new HospitalSiteException(Cause.MISSING));
        try {
            return new HospitalCode(site);
        } catch (IllegalArgumentException malformed) {
            throw new HospitalSiteException(Cause.INVALID);
        }
    }

    @Override
    public Optional<HospitalCode> restriction() {
        boolean staff = token().stream().flatMap(token -> token.getAuthorities().stream())
                .anyMatch(authority -> STAFF.contains(authority.getAuthority()));
        return staff ? Optional.empty() : Optional.of(required());
    }

    private static Optional<JwtAuthenticationToken> token() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken token ? Optional.of(token) : Optional.empty();
    }
}

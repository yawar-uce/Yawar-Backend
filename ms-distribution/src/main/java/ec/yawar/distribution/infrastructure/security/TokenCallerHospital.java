package ec.yawar.distribution.infrastructure.security;

import ec.yawar.distribution.application.HospitalCodeRequiredException;
import ec.yawar.distribution.application.HospitalSiteException;
import ec.yawar.distribution.application.HospitalSiteException.Cause;
import ec.yawar.distribution.application.UnknownHospitalException;
import ec.yawar.distribution.application.port.out.CallerHospital;
import ec.yawar.distribution.application.port.out.KnownHospitals;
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
    private static final String LOGISTICS = "ROLE_logistics";
    private static final Set<String> STAFF = Set.of(LOGISTICS, "ROLE_administrator", "ROLE_auditor");

    private final KnownHospitals hospitals;

    TokenCallerHospital(KnownHospitals hospitals) {
        this.hospitals = hospitals;
    }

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

    /** Only logistics may name a hospital: the other roles of the staff see every request, but register none. */
    @Override
    public HospitalCode orderingFor(Optional<HospitalCode> named) {
        if (hasAny(Set.of(LOGISTICS))) {
            HospitalCode hospital = named.orElseThrow(HospitalCodeRequiredException::new);
            if (!hospitals.contains(hospital)) {
                throw new UnknownHospitalException();
            }
            return hospital;
        }
        HospitalCode own = required();
        if (named.isPresent() && !named.get().equals(own)) {
            throw new HospitalSiteException(Cause.NOT_ALLOWED);
        }
        return own;
    }

    @Override
    public Optional<HospitalCode> restriction() {
        return hasAny(STAFF) ? Optional.empty() : Optional.of(required());
    }

    private static boolean hasAny(Set<String> authorities) {
        return token().stream().flatMap(token -> token.getAuthorities().stream())
                .anyMatch(authority -> authorities.contains(authority.getAuthority()));
    }

    private static Optional<JwtAuthenticationToken> token() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken token ? Optional.of(token) : Optional.empty();
    }
}

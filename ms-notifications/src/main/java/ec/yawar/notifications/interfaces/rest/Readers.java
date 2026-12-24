package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.inbox.Reader;
import java.util.Collection;
import java.util.stream.Collectors;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Reads from the token who is asking. */
public final class Readers {

    private static final String ROLE = "ROLE_";

    private Readers() {
    }

    static Reader of(JwtAuthenticationToken user) {
        return of(user.getToken(), user.getAuthorities());
    }

    public static Reader of(Jwt token, Collection<? extends GrantedAuthority> authorities) {
        return new Reader(token.getSubject(), authorities.stream().map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith(ROLE)).map(a -> a.substring(ROLE.length())).collect(Collectors.toSet()),
                token.getClaimAsString("site"));
    }
}

package ec.yawar.distribution.infrastructure.security;

import ec.yawar.distribution.application.port.out.CurrentActor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * {@link CurrentActor} from the security context of the thread: the subject of the Keycloak token on a REST request,
 * {@code system} on the threads of the consumers and the jobs, where nobody is signed in.
 */
@Component
class SecurityContextActor implements CurrentActor {

    @Override
    public String id() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token && token.isAuthenticated()) {
            String subject = token.getToken().getSubject();
            if (subject != null && !subject.isBlank()) {
                return subject;
            }
        }
        return SYSTEM;
    }
}

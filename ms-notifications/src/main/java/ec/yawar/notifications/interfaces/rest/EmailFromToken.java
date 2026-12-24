package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.contact.ContactSettings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Before any request of a donor, keeps the address of the token when Keycloak verified it. It is the only way an address
 * gets here: no request body carries one.
 */
@Component
class EmailFromToken implements HandlerInterceptor, WebMvcConfigurer {

    private final ContactSettings settings;

    EmailFromToken(ContactSettings settings) {
        this.settings = settings;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/notifications/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token
                && token.getAuthorities().stream().anyMatch(a -> "ROLE_donor".equals(a.getAuthority()))
                && Boolean.TRUE.equals(token.getToken().getClaimAsBoolean("email_verified"))) {
            String email = token.getToken().getClaimAsString("email");
            if (email != null && !email.isBlank()) {
                settings.rememberEmail(token.getName(), email);
            }
        }
        return true;
    }
}

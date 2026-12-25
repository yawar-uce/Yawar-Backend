package ec.yawar.gateway.ratelimit;

import java.util.ArrayList;
import org.springframework.cloud.gateway.filter.headers.HttpHeadersFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

/**
 * Tells every service who is calling: {@code X-Forwarded-For} leaves the gateway with one address, the one the gateway
 * itself limits by ({@link ClientAddress}), and never with what the caller wrote in that header. Without it the
 * gateway forwards no such header at all (the library drops it unless every proxy is declared trusted), and a service
 * that limits attempts per address, like the public way out of the invitations in ms-notifications, would count
 * everybody as one caller.
 */
@Component
class ForwardedClientAddressFilter implements HttpHeadersFilter, Ordered {

    static final String HEADER = "X-Forwarded-For";

    @Override
    public HttpHeaders filter(HttpHeaders input, ServerWebExchange exchange) {
        HttpHeaders forwarded = new HttpHeaders();
        input.forEach((name, values) -> {
            if (!HEADER.equalsIgnoreCase(name)) {
                forwarded.put(name, new ArrayList<>(values));
            }
        });
        String address = ClientAddress.of(exchange);
        if (!ClientAddress.UNKNOWN.equals(address)) {
            forwarded.set(HEADER, address);
        }
        return forwarded;
    }

    @Override
    public boolean supports(Type type) {
        return type == Type.REQUEST;
    }

    /** Last: nothing after it takes the header away again. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}

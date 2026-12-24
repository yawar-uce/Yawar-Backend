package ec.yawar.notifications.interfaces.realtime;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class RealTimeConfig implements WebSocketConfigurer {

    private final RealTime realTime;

    RealTimeConfig(RealTime realTime) {
        this.realTime = realTime;
    }

    /** Any origin: there is no cookie another page could use, and without a token nothing is sent. */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(realTime, "/ws").setAllowedOriginPatterns("*");
    }
}

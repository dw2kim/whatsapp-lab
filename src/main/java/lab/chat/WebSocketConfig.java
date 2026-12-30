package lab.chat;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/**
 * GET /ws?userId=alice&clientId=phone upgrades to a WebSocket. No login: the query parameters are
 * the user and their device (lab only). Without clientId it is "main".
 */
@Configuration
@EnableWebSocket
class WebSocketConfig implements WebSocketConfigurer {

    private final WebSocketHandler handler;

    /** With DEMO=true the limits stand in front of the handler. */
    WebSocketConfig(ChatSocketHandler handler, ObjectProvider<DemoLimits> limits) {
        DemoLimits inFront = limits.getIfAvailable();
        this.handler = inFront == null ? handler : inFront;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws")
                .addInterceptors(new IdsFromQuery())
                .setAllowedOrigins("*");
    }

    /**
     * Reads the ids from the query string, percent-decoded: bob#1 is sent as bob%231. Answers 400 and
     * refuses the upgrade if userId is missing or an id is broken.
     */
    static class IdsFromQuery implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                WebSocketHandler wsHandler, Map<String, Object> attributes) {
            String userId;
            String clientId;
            try {
                // The raw query: request.getURI() quietly repairs a broken escape like %zz.
                var servletRequest = ((ServletServerHttpRequest) request).getServletRequest();
                servletRequest.getParameterMap();          // Tomcat's own check; else it answers 500 later
                var query = UriComponentsBuilder.newInstance().query(servletRequest.getQueryString()).build().getQueryParams();
                userId = decode(query.getFirst("userId"));
                clientId = decode(query.getFirst("clientId"));
            } catch (IllegalArgumentException | IllegalStateException e) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }
            if (userId == null || userId.isBlank()) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }
            attributes.put(ChatSocketHandler.USER_ID, userId);
            attributes.put(ChatSocketHandler.CLIENT_ID, clientId == null || clientId.isBlank() ? "main" : clientId);
            return true;
        }

        private static String decode(String value) {
            if (value == null) {
                return null;
            }
            String id = UriUtils.decode(value, StandardCharsets.UTF_8);
            if (id.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("control character");   // Postgres cannot store %00
            }
            return id;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                WebSocketHandler wsHandler, Exception exception) {
        }
    }
}

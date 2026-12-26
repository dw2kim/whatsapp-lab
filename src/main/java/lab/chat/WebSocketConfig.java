package lab.chat;

import java.util.Map;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * GET /ws?userId=alice&clientId=phone upgrades to a WebSocket. No login: the query parameters are
 * the user and their device (lab only). Without clientId it is "main".
 */
@Configuration
@EnableWebSocket
class WebSocketConfig implements WebSocketConfigurer {

    private final ChatSocketHandler handler;

    WebSocketConfig(ChatSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws")
                .addInterceptors(new IdsFromQuery())
                .setAllowedOrigins("*");
    }

    /** Reads userId from the query string; answers 400 and refuses the upgrade if it is missing. */
    static class IdsFromQuery implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                WebSocketHandler wsHandler, Map<String, Object> attributes) {
            var query = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams();
            String userId = query.getFirst("userId");
            String clientId = query.getFirst("clientId");
            if (userId == null || userId.isBlank()) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }
            attributes.put(ChatSocketHandler.USER_ID, userId);
            attributes.put(ChatSocketHandler.CLIENT_ID, clientId == null || clientId.isBlank() ? "main" : clientId);
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                WebSocketHandler wsHandler, Exception exception) {
        }
    }
}

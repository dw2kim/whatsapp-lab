package lab.chat;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

/**
 * ROUTE=local: this server's own sockets and nothing else (steps 2-4). With two servers this is
 * the break: a user connected to the other one looks offline.
 */
@Component
@ConditionalOnProperty(name = "lab.route", havingValue = "local")
class LocalRouter implements Router {

    private final Sockets sockets;

    LocalRouter(Sockets sockets) {
        this.sockets = sockets;
    }

    @Override
    public void register(String userId, String clientId, WebSocketSession session) {
        sockets.register(userId, clientId, session);
    }

    @Override
    public void unregister(String userId, String clientId, WebSocketSession session) {
        sockets.unregister(userId, clientId, session);
    }

    @Override
    public boolean push(String userId, String json) {
        return sockets.push(userId, json);
    }

    @Override
    public boolean isOnline(String userId) {
        return sockets.has(userId);
    }
}

package lab.chat;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * userId -> open WebSocket, in this process's memory only.
 * One socket per user (a second connect replaces the first; several devices come in step 8).
 * Nothing here survives a restart, and another server cannot see it: finding the right server is the Router's job (step 5).
 */
@Component
class Sockets {

    private static final Logger log = LoggerFactory.getLogger(Sockets.class);

    private final Map<String, WebSocketSession> byUser = new ConcurrentHashMap<>();

    void register(String userId, WebSocketSession session) {
        byUser.put(userId, session);
    }

    /** Removes the user only if this is still their socket (a newer one may have replaced it). */
    void unregister(String userId, WebSocketSession session) {
        byUser.remove(userId, session);
    }

    boolean has(String userId) {
        return byUser.containsKey(userId);
    }

    /** Is this the user's newest socket here? An older one gets no pushes any more. */
    boolean isCurrent(String userId, WebSocketSession session) {
        return byUser.get(userId) == session;
    }

    int online() {
        return byUser.size();
    }

    /**
     * Pushes to the user's socket if they are online here. Returns false if not, or if the
     * push failed: with inbox or cursor they catch up on reconnect, with naive it is lost.
     */
    boolean push(String userId, String json) {
        WebSocketSession session = byUser.get(userId);
        if (session == null || !session.isOpen()) {
            return false;
        }
        try {
            session.sendMessage(new TextMessage(json));
            return true;
        } catch (IOException | RuntimeException e) {
            // RuntimeException covers SessionLimitExceededException (the decorator's buffer
            // or send time limit). Not catching it would close the *sender's* socket.
            log.warn("push to {} failed, closing the socket: {}", userId, e.toString());
            unregister(userId, session);
            // Over the limit, the decorator silently drops every later message. Close, so the
            // client reconnects and catches up. In its own thread: closing a stuck socket can
            // block, and this is the sender's thread.
            Thread.ofVirtual().start(() -> close(userId, session));
            return false;
        }
    }

    private static void close(String userId, WebSocketSession session) {
        try {
            session.close(CloseStatus.SESSION_NOT_RELIABLE);
        } catch (IOException | RuntimeException e) {
            log.warn("closing the socket of {} failed: {}", userId, e.toString());
        }
    }
}

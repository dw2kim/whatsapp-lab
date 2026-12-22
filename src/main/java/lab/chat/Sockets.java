package lab.chat;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The naive design's core: userId -> open WebSocket, in this process's memory only.
 * One socket per user (a second connect replaces the first; several devices come in step 8).
 * Nothing here survives a restart, and another server cannot see it (step 5).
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

    int online() {
        return byUser.size();
    }

    /**
     * Pushes to the user's socket if they are online here. Returns false if not: the caller
     * has nowhere else to put the message, so for this user it is gone.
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
            log.warn("push to {} failed: {}", userId, e.toString());
            return false;
        }
    }
}

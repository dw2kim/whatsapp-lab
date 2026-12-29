package lab.chat;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * userId -> clientId -> open WebSocket, in this process's memory only.
 * One socket per client (a second connect replaces the first), several clients per user (step 8).
 * Nothing here survives a restart, and another server cannot see it: finding the right server is the Router's job (step 5).
 */
@Component
class Sockets {

    private static final Logger log = LoggerFactory.getLogger(Sockets.class);

    /** The inner maps are never changed, only replaced, so they can be read without a lock. */
    private final Map<String, Map<String, WebSocketSession>> byUser = new ConcurrentHashMap<>();

    void register(String userId, String clientId, WebSocketSession session) {
        byUser.compute(userId, (user, old) -> {
            Map<String, WebSocketSession> clients = old == null ? new HashMap<>() : new HashMap<>(old);
            clients.put(clientId, session);
            return clients;
        });
    }

    /** Removes the client only if this is still its socket (a newer one may have replaced it). */
    void unregister(String userId, String clientId, WebSocketSession session) {
        byUser.computeIfPresent(userId, (user, old) -> {
            Map<String, WebSocketSession> clients = new HashMap<>(old);
            clients.remove(clientId, session);
            return clients.isEmpty() ? null : clients;
        });
    }

    boolean has(String userId) {
        return byUser.containsKey(userId);
    }

    /** Everyone with an open socket here. */
    Set<String> users() {
        return Set.copyOf(byUser.keySet());
    }

    /** Is this the client's newest socket here? An older one gets no pushes any more. */
    boolean isCurrent(String userId, String clientId, WebSocketSession session) {
        return byUser.getOrDefault(userId, Map.of()).get(clientId) == session;
    }

    /** Open sockets, so a user with a phone and a laptop counts twice. */
    int online() {
        return byUser.values().stream().mapToInt(Map::size).sum();
    }

    /**
     * Pushes to every client of the user that is online here. Returns false if there is none, or
     * if the push failed: with inbox or cursor they catch up on reconnect, with naive it is lost.
     */
    boolean push(String userId, String json) {
        List<Map.Entry<String, WebSocketSession>> clients = List.copyOf(byUser.getOrDefault(userId, Map.of()).entrySet());
        if (clients.isEmpty()) {
            return false;
        }
        // A thread each for all but the first: a phone in a tunnel must not hold up the laptop.
        for (var other : clients.subList(1, clients.size())) {
            Thread.ofVirtual().start(() -> push(userId, other.getKey(), other.getValue(), json));
        }
        var first = clients.getFirst();
        return push(userId, first.getKey(), first.getValue(), json) || clients.size() > 1;
    }

    private boolean push(String userId, String clientId, WebSocketSession session, String json) {
        if (!session.isOpen()) {
            return false;
        }
        try {
            session.sendMessage(new TextMessage(json));
            return true;
        } catch (IOException | RuntimeException e) {
            // RuntimeException covers SessionLimitExceededException (the decorator's buffer
            // or send time limit). Not catching it would close the *sender's* socket.
            log.warn("push to {}/{} failed, closing the socket: {}", userId, clientId, e.toString());
            unregister(userId, clientId, session);
            // Over the limit, the decorator silently drops every later message. Close, so the
            // client reconnects and catches up. In its own thread: closing a stuck socket can
            // block, and this is the sender's thread.
            Thread.ofVirtual().start(() -> close(userId, clientId, session));
            return false;
        }
    }

    private static void close(String userId, String clientId, WebSocketSession session) {
        try {
            session.close(CloseStatus.SESSION_NOT_RELIABLE);
        } catch (IOException | RuntimeException e) {
            log.warn("closing the socket of {}/{} failed: {}", userId, clientId, e.toString());
        }
    }
}

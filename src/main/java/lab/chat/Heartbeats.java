package lab.chat;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.json.JsonMapper;

/**
 * Step 6: finds sockets that look open but are dead (docs/design/05-deep-dives.md section 4).
 * Every 10 s: ping everyone; 5 s later, close whoever sent nothing since. So a dead client is
 * found within 15 s. The client reconnects and its inbox brings what it missed.
 * Step 7: the ping also carries the user's latest sequence number (UserSeqs), so a client that is
 * alive but missed a push finds out too.
 */
@Component
class Heartbeats {

    private static final Logger log = LoggerFactory.getLogger(Heartbeats.class);
    private static final CloseStatus NO_PONG = CloseStatus.SESSION_NOT_RELIABLE.withReason("no pong");

    /** Every open socket -> when we last heard from it. Not Sockets: that knows only the newest per user. */
    private final Map<WebSocketSession, Long> lastHeard = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Duration pongWithin;
    private final Sockets sockets;
    private final UserSeqs userSeqs;
    private final JsonMapper json;

    Heartbeats(@Value("${lab.heartbeat.every}") Duration every,
            @Value("${lab.heartbeat.pong-within}") Duration pongWithin,
            Sockets sockets, UserSeqs userSeqs, JsonMapper json) {
        this.pongWithin = pongWithin;
        this.sockets = sockets;
        this.userSeqs = userSeqs;
        this.json = json;
        if (every.isPositive()) {
            timer.scheduleAtFixedRate(this::pingAll, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    void opened(WebSocketSession session) {
        lastHeard.put(session, System.nanoTime());
        if (!session.isOpen()) {
            lastHeard.remove(session);                     // closed while connecting: closed() came first
        }
    }

    /** Any command proves the client is alive, not only a pong. */
    void heardFrom(WebSocketSession session) {
        lastHeard.replace(session, System.nanoTime());
    }

    void closed(WebSocketSession session) {
        lastHeard.remove(session);
    }

    private void pingAll() {
        // One Redis read for everyone on this server, not one per user.
        Set<String> users = lastHeard.keySet().stream().map(Heartbeats::userId).collect(Collectors.toSet());
        Map<String, Long> seqs = userSeqs.current(users);
        long pingedAt = System.nanoTime();
        for (WebSocketSession session : lastHeard.keySet()) {
            // A thread each: writing to a dead socket can block, and must not delay the others.
            // Only the client's newest socket gets the number: an older one gets no pushes, so it
            // would always look behind, and ack away messages that the new one still needs.
            String userId = userId(session);
            Long userSeq = sockets.isCurrent(userId, clientId(session), session) ? seqs.get(userId) : null;
            Thread.ofVirtual().start(() -> ping(session, userSeq));
        }
        timer.schedule(() -> closeSilentSince(pingedAt), pongWithin.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void ping(WebSocketSession session, Long userSeq) {
        try {
            session.sendMessage(new TextMessage(json.writeValueAsString(new Protocol.Ping(userSeq))));
        } catch (IOException | RuntimeException e) {
            // Do not wait for the pong: over its limit, the decorator silently drops every later
            // message, while a slow client may still look alive.
            log.info("ping to {}/{} failed, closing: {}", userId(session), clientId(session), e.toString());
            close(session);
        }
    }

    private void closeSilentSince(long pingedAt) {
        lastHeard.forEach((session, heard) -> {
            if (heard - pingedAt < 0) {
                log.info("{}/{} sent no pong, closing", userId(session), clientId(session));
                Thread.ofVirtual().start(() -> close(session));
            }
        });
    }

    private static void close(WebSocketSession session) {
        try {
            session.close(NO_PONG);
        } catch (IOException | RuntimeException e) {
            log.warn("close failed: {}", e.toString());
        }
    }

    private static String userId(WebSocketSession session) {
        return (String) session.getAttributes().get(ChatSocketHandler.USER_ID);
    }

    private static String clientId(WebSocketSession session) {
        return (String) session.getAttributes().get(ChatSocketHandler.CLIENT_ID);
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}

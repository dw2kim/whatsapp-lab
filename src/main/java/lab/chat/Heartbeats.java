package lab.chat;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import jakarta.annotation.PreDestroy;

/**
 * Step 6: finds sockets that look open but are dead (docs/design/05-deep-dives.md section 4).
 * Every 10 s: ping everyone; 5 s later, close whoever sent nothing since. So a dead client is
 * found within 15 s. The client reconnects and its inbox brings what it missed.
 */
@Component
class Heartbeats {

    private static final Logger log = LoggerFactory.getLogger(Heartbeats.class);
    private static final TextMessage PING = new TextMessage("{\"type\":\"ping\"}");
    private static final CloseStatus NO_PONG = CloseStatus.SESSION_NOT_RELIABLE.withReason("no pong");

    /** Every open socket -> when we last heard from it. Not Sockets: that knows only the newest per user. */
    private final Map<WebSocketSession, Long> lastHeard = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Duration pongWithin;

    Heartbeats(@Value("${lab.heartbeat.every}") Duration every,
            @Value("${lab.heartbeat.pong-within}") Duration pongWithin) {
        this.pongWithin = pongWithin;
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
        long pingedAt = System.nanoTime();
        for (WebSocketSession session : lastHeard.keySet()) {
            // A thread each: writing to a dead socket can block, and must not delay the others.
            Thread.ofVirtual().start(() -> ping(session));
        }
        timer.schedule(() -> closeSilentSince(pingedAt), pongWithin.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void ping(WebSocketSession session) {
        try {
            session.sendMessage(PING);
        } catch (IOException | RuntimeException e) {
            // Do not wait for the pong: over its limit, the decorator silently drops every later
            // message, while a slow client may still look alive.
            log.info("ping to {} failed, closing: {}", session.getAttributes().get(ChatSocketHandler.USER_ID), e.toString());
            close(session);
        }
    }

    private void closeSilentSince(long pingedAt) {
        lastHeard.forEach((session, heard) -> {
            if (heard - pingedAt < 0) {
                log.info("{} sent no pong, closing", session.getAttributes().get(ChatSocketHandler.USER_ID));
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

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}

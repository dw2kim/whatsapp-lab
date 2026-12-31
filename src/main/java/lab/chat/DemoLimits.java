package lab.chat;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Not a lab step: limits for the public web demo, which has no login. Sits in front of
 * ChatSocketHandler, and exists only with DEMO=true, so the steps and load tests see no limits.
 */
@Component
@ConditionalOnProperty(name = "lab.demo", havingValue = "true")
class DemoLimits extends WebSocketHandlerDecorator {

    static final int MAX_NAME = 40;
    static final int MAX_BODY = 500;
    static final int MAX_PER_MINUTE = 30;
    static final int MAX_PARTICIPANTS = 10;
    private static final String FULL = "the demo is full, try again later";
    private static final String BUSY = "the demo is busy, try again in a minute";

    /** Changed by tests only. */
    volatile int maxConnections = 200;
    volatile long maxStored = 50_000;
    volatile int maxNewPerMinute = 300;

    private final JdbcClient db;
    private final JsonMapper json;

    /** All new connections together: each new name leaves a row in client and in last_seen. */
    private final Minute connected = new Minute();
    /** Session id -> what this connection stored lately. Refused connections are not in here. */
    private final Map<String, Minute> open = new ConcurrentHashMap<>();
    /** Messages and chats in the database, roughly: counted now and then, +1 in between. */
    private final AtomicLong stored = new AtomicLong();

    DemoLimits(ChatSocketHandler handler, JdbcClient db, JsonMapper json) {
        super(handler);
        this.db = db;
        this.json = json;
        recount();
    }

    void recount() {
        stored.set(db.sql("select (select count(*) from message) + (select count(*) from chat)")
                .query(Long.class)
                .single());
    }

    int connections() {
        return open.size();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String refused = tooLong((String) session.getAttributes().get(ChatSocketHandler.USER_ID))
                || tooLong((String) session.getAttributes().get(ChatSocketHandler.CLIENT_ID)) ? "name too long"
                : admit(session);
        if (refused != null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason(refused));
            return;
        }
        super.afterConnectionEstablished(session);
    }

    /** Null, or why not. synchronized: two connections must not both take the last place. */
    private synchronized String admit(WebSocketSession session) {
        if (open.size() >= maxConnections) {
            return FULL;
        }
        if (!connected.oneMore(maxNewPerMinute)) {
            return BUSY;
        }
        open.put(session.getId(), new Minute());
        return null;
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        if (open.remove(session.getId()) != null) {        // the handler never heard of a refused one
            super.afterConnectionClosed(session, status);
        }
    }

    @Override
    public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
        Minute minute = open.get(session.getId());
        if (minute == null) {
            return;                                        // refused; this was already on its way
        }
        Protocol.Command cmd = message instanceof TextMessage text ? parse(text) : null;
        if (cmd != null && ("sendMessage".equals(cmd.type()) || "createChat".equals(cmd.type()))) {
            String refused = refusal((String) session.getAttributes().get(ChatSocketHandler.USER_ID), cmd, minute);
            if (refused != null) {
                reply(session, new Protocol.Failed(cmd.type(), refused));
                return;
            }
        }
        super.handleMessage(session, message);
    }

    /** Only what is stored is limited: acks and pongs must always get through. */
    private String refusal(String userId, Protocol.Command cmd, Minute minute) {
        List<String> participants = cmd.participants() == null ? List.of() : cmd.participants();
        if (cmd.body() != null && cmd.body().length() > MAX_BODY) {
            return "message too long";
        }
        if (tooLong(cmd.name()) || participants.stream().anyMatch(DemoLimits::tooLong)) {
            return "name too long";
        }
        var people = new HashSet<>(participants);
        people.add(userId);                                // createChat adds the creator too
        if (people.size() > MAX_PARTICIPANTS) {
            return "too many participants";
        }
        if (!minute.oneMore(MAX_PER_MINUTE)) {
            return "too fast, wait a minute";
        }
        if (stored.get() >= maxStored) {
            return FULL;
        }
        stored.incrementAndGet();
        return null;
    }

    /** Broken JSON is the handler's business: it closes the connection. */
    private Protocol.Command parse(TextMessage text) {
        try {
            return json.readValue(text.getPayload(), Protocol.Command.class);
        } catch (JacksonException e) {
            return null;
        }
    }

    private void reply(WebSocketSession session, Object body) throws IOException {
        ChatSocketHandler.out(session).sendMessage(new TextMessage(json.writeValueAsString(body)));
    }

    /** In characters as people count them: an emoji is one. */
    private static boolean tooLong(String name) {
        return name != null && name.codePointCount(0, name.length()) > MAX_NAME;
    }

    /**
     * Used by one thread at a time: a connection's messages are handled one after the other, and
     * admit() is synchronized.
     */
    private static class Minute {
        private long startedAt = System.nanoTime();
        private int count;

        boolean oneMore(int max) {
            long now = System.nanoTime();
            if (now - startedAt >= TimeUnit.MINUTES.toNanos(1)) {
                startedAt = now;
                count = 0;
            }
            return ++count <= max;
        }
    }
}

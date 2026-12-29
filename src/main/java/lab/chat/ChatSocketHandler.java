package lab.chat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The chat server (docs/design/04-high-level-design.md sections 1-2): one WebSocket per client (device),
 * JSON commands in, JSON replies and pushes out.
 */
@Component
class ChatSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatSocketHandler.class);

    static final String USER_ID = "userId";
    static final String CLIENT_ID = "clientId";
    private static final String OUT = "out";

    private final ChatStore store;
    private final Sockets sockets;
    private final Router router;
    private final Heartbeats heartbeats;
    private final UserSeqs userSeqs;
    private final LastSeen lastSeen;
    private final JsonMapper json;

    ChatSocketHandler(ChatStore store, Sockets sockets, Router router, Heartbeats heartbeats,
            UserSeqs userSeqs, LastSeen lastSeen, JsonMapper json) {
        this.store = store;
        this.sockets = sockets;
        this.router = router;
        this.heartbeats = heartbeats;
        this.userSeqs = userSeqs;
        this.lastSeen = lastSeen;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        // A raw session must not be written by two threads at once. Alice's reply and Bob's
        // push to Alice can happen together, so every write goes through this decorator.
        var out = new ConcurrentWebSocketSessionDecorator(session, 5_000, 64 * 1024);
        session.getAttributes().put(OUT, out);
        String userId = userId(session);
        String clientId = clientId(session);
        if (store.delivery() == Delivery.INBOX) {
            try {
                store.addClient(userId, clientId);
            } catch (ChatStore.Failure f) {
                log.info("{}/{} refused: {}", userId, clientId, f.getMessage());
                session.close(CloseStatus.POLICY_VIOLATION.withReason(f.getMessage()));
                return;
            }
        }
        // Register before reading the inbox (with ROUTE=pubsub: subscribe to the user's channel). A message stored
        // while we read the inbox below is then pushed live instead of waiting for the next
        // reconnect. It may come twice; clients drop duplicates by message id.
        router.register(userId, clientId, out);

        // Every chat the user is in, so a user who was offline when it was created learns
        // about it (and, with DELIVERY=cursor, knows which chats to sync).
        for (ChatStore.NewChat chat : store.chatsOf(userId)) {
            out.sendMessage(new TextMessage(json.writeValueAsString(new Protocol.ChatUpdate(chat))));
        }
        int waiting = store.delivery() == Delivery.INBOX ? pushInbox(session) : 0;
        // Only now: the server reads nothing from this client, no pong either, until this method
        // returns. Started earlier, a slow client with a big inbox is closed on every reconnect.
        heartbeats.opened(out);
        log.info("{}/{} connected (online: {}, pushed from inbox: {})", userId, clientId, sockets.online(), waiting);
    }

    /** Everything the client has not acked, then "synced". On connect, and when it asks (step 7). */
    private int pushInbox(WebSocketSession session) throws IOException {
        String userId = userId(session);
        // The number first, the inbox second. The other way round, a message stored in between
        // would be counted in the number but missing from the inbox: missed for good.
        Long userSeq = userSeqs.current(List.of(userId)).get(userId);
        List<ChatStore.StoredMessage> waiting = store.inbox(userId, clientId(session));
        for (ChatStore.StoredMessage m : waiting) {
            waitForEmptyBuffer(out(session));
            reply(session, new Protocol.NewMessage(m));
        }
        reply(session, new Protocol.Synced(userSeq));
        return waiting.size();
    }

    /**
     * While another thread (a live push) is writing to a slow client, our writes do not block, they
     * pile up in the decorator's buffer, and over 64 KB it closes the socket. So let it drain.
     */
    private static void waitForEmptyBuffer(ConcurrentWebSocketSessionDecorator out) {
        while (out.isOpen() && out.getBufferSize() > 0) {
            LockSupport.parkNanos(1_000_000);              // 1 ms
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String userId = userId(session);
        heartbeats.closed(out(session));
        lastSeen.disconnected(userId);                     // before unregister, see LastSeen.of
        router.unregister(userId, clientId(session), out(session));
        log.info("{}/{} disconnected (online: {})", userId, clientId(session), sockets.online());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage text) throws IOException {
        if (!session.isOpen()) {
            return;                                        // we closed it (a 4th client); this was already on its way
        }
        heartbeats.heardFrom(out(session));
        lastSeen.heardFrom(userId(session));
        Protocol.Command cmd;
        try {
            cmd = json.readValue(text.getPayload(), Protocol.Command.class);
        } catch (JacksonException e) {
            session.close(CloseStatus.BAD_DATA.withReason("bad JSON"));
            return;
        }
        String type = cmd.type() == null ? "" : cmd.type();
        switch (type) {
            case "createChat" -> createChat(session, cmd);
            case "sendMessage" -> sendMessage(session, cmd);
            case "ack" -> ack(session, cmd);
            case "sync" -> sync(session, cmd);
            case "removeClient" -> removeClient(session, cmd);
            case "getLastSeen" -> getLastSeen(session, cmd);
            case "pong" -> { }                             // heardFrom above is all it takes
            default -> session.close(CloseStatus.BAD_DATA.withReason("unknown command: " + type));
        }
    }

    private void createChat(WebSocketSession session, Protocol.Command cmd) throws IOException {
        String userId = userId(session);
        ChatStore.NewChat chat;
        try {
            chat = store.createChat(userId, cmd.name(), cmd.participants());
        } catch (ChatStore.Failure f) {
            reply(session, new Protocol.Failed("createChat", f.getMessage()));
            return;
        }
        reply(session, new Protocol.ChatCreated(chat.chatId()));

        // Best effort: tell everyone who is online now, the creator's other devices too. Offline
        // users learn about the chat on connect from step 4 on.
        String update = json.writeValueAsString(new Protocol.ChatUpdate(chat));
        for (String user : chat.participants()) {
            router.push(user, update);
        }
    }

    private void sendMessage(WebSocketSession session, Protocol.Command cmd) throws IOException {
        String userId = userId(session);
        ChatStore.StoredMessage m;
        try {
            m = store.saveMessage(userId, clientId(session), cmd.chatId(), cmd.body());   // committed here
        } catch (ChatStore.Failure f) {
            reply(session, new Protocol.Failed("sendMessage", f.getMessage()));
            return;
        }
        try {
            reply(session, new Protocol.MessageStored(m.messageId()));
        } finally {
            // Also when the sender is gone: the message is stored, so its recipients must hear.
            countAndPush(m);
        }
    }

    private void countAndPush(ChatStore.StoredMessage m) {
        // Push to whoever is online right now. Best effort in every mode: with inbox or cursor
        // the message is also remembered, so a failed push is caught up on reconnect.
        // Also to the sender: their other devices must show it (step 8). The device that sent it gets
        // it too, and drops it by message id, like any duplicate.
        Map<String, Long> seqs = userSeqs.next(m.participants());
        List<String> pushed = new ArrayList<>();
        List<String> notOnline = new ArrayList<>();
        for (String user : m.participants()) {
            boolean ok = router.push(user, json.writeValueAsString(new Protocol.NewMessage(m, seqs.get(user))));
            if (!user.equals(m.senderId())) {
                (ok ? pushed : notOnline).add(user);
            }
        }
        log.info("message {} from {}: pushed to {}, not online {}", m.messageId(), m.senderId(), pushed, notOnline);
    }

    /** Option A: the client has the message; its inbox row can go. Ignored in other modes. */
    private void ack(WebSocketSession session, Protocol.Command cmd) {
        if (store.delivery() == Delivery.INBOX && cmd.messageId() != null) {
            store.ack(userId(session), clientId(session), cmd.messageId());
        }
    }

    /** Step 8: "I lost my phone". Then pushes the inbox: the phone's waiting messages are in it now. */
    private void removeClient(WebSocketSession session, Protocol.Command cmd) throws IOException {
        try {
            store.removeClient(userId(session), cmd.clientId(), clientId(session));
        } catch (ChatStore.Failure f) {
            reply(session, new Protocol.Failed("removeClient", f.getMessage()));
            return;
        }
        reply(session, new Protocol.ClientRemoved());
        syncInbox(session);
    }

    /** Step 9: "is bob there, and if not, since when?" */
    private void getLastSeen(WebSocketSession session, Protocol.Command cmd) throws IOException {
        String target = cmd.targetUserId();
        if (target == null || target.isBlank()) {
            reply(session, new Protocol.Failed("getLastSeen", "targetUserId missing"));
            return;
        }
        reply(session, new Protocol.LastSeenIs(target, lastSeen.of(target)));
    }

    /**
     * "What did I miss?" Option A (step 7): the inbox again. Option B: every message of the chat
     * after the client's cursor, in seq order.
     */
    private void sync(WebSocketSession session, Protocol.Command cmd) throws IOException {
        if (store.delivery() == Delivery.INBOX) {
            syncInbox(session);
            return;
        }
        if (store.delivery() != Delivery.CURSOR) {
            reply(session, new Protocol.Failed("sync", "sync needs DELIVERY=inbox or cursor"));
            return;
        }
        List<ChatStore.StoredMessage> missed;
        try {
            missed = store.messagesAfter(userId(session), cmd.chatId(), cmd.afterSeq());
        } catch (ChatStore.Failure f) {
            reply(session, new Protocol.Failed("sync", f.getMessage()));
            return;
        }
        for (ChatStore.StoredMessage m : missed) {
            reply(session, new Protocol.NewMessage(m));
        }
    }

    private void syncInbox(WebSocketSession session) throws IOException {
        String userId = userId(session);
        WebSocketSession out = out(session);
        if (!sockets.isCurrent(userId, clientId(session), out)) {
            return;                                        // an old socket; see Heartbeats.pingAll
        }
        // As on connect: no pong is read until the inbox is pushed, so stop waiting for one.
        heartbeats.closed(out);
        try {
            log.info("{}/{} asked for its inbox: {} pushed", userId, clientId(session), pushInbox(session));
        } finally {
            heartbeats.opened(out);
        }
    }

    private void reply(WebSocketSession session, Object body) throws IOException {
        out(session).sendMessage(new TextMessage(json.writeValueAsString(body)));
    }

    private static String userId(WebSocketSession session) {
        return (String) session.getAttributes().get(USER_ID);
    }

    private static String clientId(WebSocketSession session) {
        return (String) session.getAttributes().get(CLIENT_ID);
    }

    private static ConcurrentWebSocketSessionDecorator out(WebSocketSession session) {
        return (ConcurrentWebSocketSessionDecorator) session.getAttributes().get(OUT);
    }
}

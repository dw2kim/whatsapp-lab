package lab.chat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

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
 * The chat server (docs/design/04-high-level-design.md sections 1-2): one WebSocket per user,
 * JSON commands in, JSON replies and pushes out.
 */
@Component
class ChatSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatSocketHandler.class);

    static final String USER_ID = "userId";
    private static final String OUT = "out";

    private final ChatStore store;
    private final Sockets sockets;
    private final JsonMapper json;

    ChatSocketHandler(ChatStore store, Sockets sockets, JsonMapper json) {
        this.store = store;
        this.sockets = sockets;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // A raw session must not be written by two threads at once. Alice's reply and Bob's
        // push to Alice can happen together, so every write goes through this decorator.
        var out = new ConcurrentWebSocketSessionDecorator(session, 5_000, 64 * 1024);
        session.getAttributes().put(OUT, out);
        String userId = userId(session);
        sockets.register(userId, out);
        log.info("{} connected (online: {})", userId, sockets.online());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String userId = userId(session);
        sockets.unregister(userId, out(session));
        log.info("{} disconnected (online: {})", userId, sockets.online());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage text) throws IOException {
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

        // Best effort: tell the others who are online now. Offline users learn about the chat
        // on connect from step 4 on.
        String update = json.writeValueAsString(new Protocol.ChatUpdate(chat));
        for (String user : chat.participants()) {
            if (!user.equals(userId)) {
                sockets.push(user, update);
            }
        }
    }

    private void sendMessage(WebSocketSession session, Protocol.Command cmd) throws IOException {
        String userId = userId(session);
        ChatStore.StoredMessage m;
        try {
            m = store.saveMessage(userId, cmd.chatId(), cmd.body());   // committed here
        } catch (ChatStore.Failure f) {
            reply(session, new Protocol.Failed("sendMessage", f.getMessage()));
            return;
        }
        reply(session, new Protocol.MessageStored(m.messageId()));

        // The naive part: push to whoever is online right now, and that is all.
        String push = json.writeValueAsString(new Protocol.NewMessage(m));
        List<String> pushed = new ArrayList<>();
        List<String> notOnline = new ArrayList<>();
        for (String user : m.participants()) {
            if (!user.equals(userId)) {
                (sockets.push(user, push) ? pushed : notOnline).add(user);
            }
        }
        log.info("message {} from {}: pushed to {}, not online {}", m.messageId(), userId, pushed, notOnline);
    }

    private void reply(WebSocketSession session, Object body) throws IOException {
        out(session).sendMessage(new TextMessage(json.writeValueAsString(body)));
    }

    private static String userId(WebSocketSession session) {
        return (String) session.getAttributes().get(USER_ID);
    }

    private static WebSocketSession out(WebSocketSession session) {
        return (WebSocketSession) session.getAttributes().get(OUT);
    }
}

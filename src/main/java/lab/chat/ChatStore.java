package lab.chat;

import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The database side of createChat and sendMessage. Plain SQL, short transactions. */
@Service
public class ChatStore {

    static final int MAX_PARTICIPANTS = 100;

    /** A rule was broken; the reason goes back to the client as FAILURE. */
    static class Failure extends RuntimeException {
        Failure(String reason) {
            super(reason);
        }
    }

    record NewChat(long chatId, String name, List<String> participants) {
    }

    record StoredMessage(long messageId, long chatId, String senderId, String body,
            OffsetDateTime createdAt, List<String> participants) {
    }

    private final JdbcClient db;

    ChatStore(JdbcClient db) {
        this.db = db;
    }

    /** One chat row and one participant row per user, in one transaction. */
    @Transactional
    public NewChat createChat(String creator, String name, List<String> others) {
        var users = new LinkedHashSet<String>();
        users.add(creator);
        if (others != null) {
            users.addAll(others);
        }
        if (users.size() < 2) {
            throw new Failure("a chat needs at least 2 participants");
        }
        if (users.size() > MAX_PARTICIPANTS) {
            throw new Failure("too many participants");
        }
        String chatName = name == null ? "" : name;

        long chatId = db.sql("insert into chat (name) values (?) returning id")
                .param(chatName)
                .query(Long.class)
                .single();
        for (String user : users) {
            db.sql("insert into chat_participant (chat_id, user_id) values (?, ?)")
                    .params(chatId, user)
                    .update();
        }
        return new NewChat(chatId, chatName, List.copyOf(users));
    }

    /**
     * Writes the message row and returns who should get it. There is no inbox yet: whoever
     * is not online when we push never gets this message (step 3 shows it).
     */
    @Transactional
    public StoredMessage saveMessage(String senderId, Long chatId, String body) {
        if (chatId == null) {
            throw new Failure("chatId missing");
        }
        if (body == null || body.isEmpty()) {
            throw new Failure("body missing");
        }
        List<String> participants = db.sql("select user_id from chat_participant where chat_id = ?")
                .param(chatId)
                .query(String.class)
                .list();
        if (participants.isEmpty()) {
            throw new Failure("chat not found");   // every chat has at least 2 participants
        }
        if (!participants.contains(senderId)) {
            throw new Failure("not a participant");
        }
        return db.sql("""
                insert into message (chat_id, sender_id, body) values (?, ?, ?)
                returning id, created_at""")
                .params(chatId, senderId, body)
                .query((rs, n) -> new StoredMessage(rs.getLong("id"), chatId, senderId, body,
                        rs.getObject("created_at", OffsetDateTime.class), participants))
                .single();
    }
}

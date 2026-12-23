package lab.chat;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The database side of the chat commands. Plain SQL, short transactions. */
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

    /** seq is null unless DELIVERY=cursor. */
    record StoredMessage(long messageId, long chatId, String senderId, String body,
            OffsetDateTime createdAt, Long seq, List<String> participants) {
    }

    private final JdbcClient db;
    private final Delivery delivery;

    ChatStore(JdbcClient db, @Value("${lab.delivery}") String delivery) {
        this.db = db;
        this.delivery = Delivery.parse(delivery);
    }

    Delivery delivery() {
        return delivery;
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
     * Writes the message and, depending on DELIVERY, what remembers who still needs it.
     * All in one transaction: SUCCESS goes out only after this commits.
     * <ul>
     * <li>naive: the message row only. Nobody remembers who still needs it (step 3).
     * <li>inbox: plus one inbox_entry per recipient (1 + N rows).
     * <li>cursor: plus the chat's counter + 1, stored as the message's seq (1 update + 1 row).
     * </ul>
     */
    @Transactional
    public StoredMessage saveMessage(String senderId, Long chatId, String body) {
        if (chatId == null) {
            throw new Failure("chatId missing");
        }
        if (body == null || body.isEmpty()) {
            throw new Failure("body missing");
        }
        List<String> participants = participants(chatId);
        if (participants.isEmpty()) {
            throw new Failure("chat not found");   // every chat has at least 2 participants
        }
        if (!participants.contains(senderId)) {
            throw new Failure("not a participant");
        }

        Long seq = delivery == Delivery.CURSOR ? nextSeq(chatId) : null;
        StoredMessage m = db.sql("""
                insert into message (chat_id, sender_id, body, seq) values (?, ?, ?, ?)
                returning id, created_at""")
                .params(chatId, senderId, body, seq)
                .query((rs, n) -> new StoredMessage(rs.getLong("id"), chatId, senderId, body,
                        rs.getObject("created_at", OffsetDateTime.class), seq, participants))
                .single();

        if (delivery == Delivery.INBOX) {
            db.sql("""
                    insert into inbox_entry (user_id, message_id)
                    select user_id, ? from chat_participant where chat_id = ? and user_id <> ?""")
                    .params(m.messageId(), chatId, senderId)
                    .update();
        }
        return m;
    }

    /** Option A: the client has it, so forget the inbox row. Acking twice is harmless. */
    public void ack(String userId, long messageId) {
        db.sql("delete from inbox_entry where user_id = ? and message_id = ?")
                .params(userId, messageId)
                .update();
    }

    /** Option A, on connect: everything still waiting for this user, oldest first. */
    public List<StoredMessage> inbox(String userId) {
        return db.sql("""
                select m.* from inbox_entry i join message m on m.id = i.message_id
                where i.user_id = ? order by m.created_at, m.id""")
                .param(userId)
                .query(ChatStore::message)
                .list();
    }

    /** Option B: the messages of a chat after the client's cursor, in seq order. */
    public List<StoredMessage> messagesAfter(String userId, Long chatId, Long afterSeq) {
        if (chatId == null || afterSeq == null) {
            throw new Failure("chatId and afterSeq needed");
        }
        if (!participants(chatId).contains(userId)) {
            throw new Failure("not a participant");
        }
        return db.sql("select * from message where chat_id = ? and seq > ? order by seq")
                .params(chatId, afterSeq)
                .query(ChatStore::message)
                .list();
    }

    /** On connect: every chat this user is in, with its participants (for chatUpdate). */
    public List<NewChat> chatsOf(String userId) {
        return db.sql("""
                select c.id, c.name, array_agg(p.user_id order by p.user_id) as users
                from chat_participant me
                join chat c on c.id = me.chat_id
                join chat_participant p on p.chat_id = c.id
                where me.user_id = ?
                group by c.id, c.name order by c.id""")
                .param(userId)
                .query((rs, n) -> new NewChat(rs.getLong("id"), rs.getString("name"),
                        Arrays.asList((String[]) rs.getArray("users").getArray())))
                .list();
    }

    /**
     * Option B: the chat's next number. The row lock on the chat is held until commit, so
     * the next sender in this chat waits and gets seq + 1 only after we committed seq. A
     * reader never sees 8 while 7 is still in flight.
     */
    private long nextSeq(long chatId) {
        return db.sql("update chat set last_seq = last_seq + 1 where id = ? returning last_seq")
                .param(chatId)
                .query(Long.class)
                .single();
    }

    private List<String> participants(long chatId) {
        return db.sql("select user_id from chat_participant where chat_id = ?")
                .param(chatId)
                .query(String.class)
                .list();
    }

    /** A message row as read back (participants are not needed there). */
    private static StoredMessage message(ResultSet rs, int n) throws SQLException {
        return new StoredMessage(rs.getLong("id"), rs.getLong("chat_id"), rs.getString("sender_id"),
                rs.getString("body"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("seq", Long.class), List.of());
    }
}

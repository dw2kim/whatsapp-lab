package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** DEMO=true: what a stranger can fill up on the public server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "lab.demo=true")
@Import(TestcontainersConfig.class)
class DemoTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient db;

    @Autowired
    ChatStore store;

    @Autowired
    DemoLimits limits;

    @Autowired
    DemoCleanup cleanup;

    @Autowired
    TransactionTemplate transaction;

    final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void usualLimits() {
        limits.maxConnections = 200;
        limits.maxStored = 50_000;
        limits.maxNewPerMinute = 300;
    }

    /** Every new name leaves a row in client and in last_seen, so a loop of connections fills the disk too. */
    @Test
    void refusesTooManyNewConnectionsInAMinute() throws Exception {
        connect("d0-ana");
        limits.maxNewPerMinute = 1;                        // this minute had one already
        TestClient bob = new TestClient(http, port, "d0-bob", json);
        assertThat(bob.closed().get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(rows("client", "d0-bob") + rows("last_seen", "d0-bob")).as("nothing written").isZero();
    }

    @Test
    void refusesOneConnectionTooMany() throws Exception {
        limits.maxConnections = limits.connections() + 1;
        connect("d1-ana");
        TestClient bob = new TestClient(http, port, "d1-bob", json);
        assertThat(bob.closed().get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(rows("client", "d1-bob") + rows("last_seen", "d1-bob")).as("nothing written").isZero();
    }

    @Test
    void aClosedConnectionMakesRoom() throws Exception {
        TestClient ana = connect("d2-ana");
        int before = limits.connections();
        limits.maxConnections = before;
        ana.close();
        ChatServerTest.await(() -> limits.connections() < before);
        connect("d2-bob");
    }

    @Test
    void refusesALongName() throws Exception {
        connect("d3-" + "x".repeat(37));
        TestClient tooLong = new TestClient(http, port, "d3-" + "x".repeat(38), json);
        assertThat(tooLong.closed().get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        connect("d3-" + "%F0%9F%98%80".repeat(37));        // an emoji counts once
    }

    @Test
    void refusesALongMessage() throws Exception {
        TestClient ana = connect("d4-ana");
        long chatId = createChat(ana, "d4-bob");
        assertThat(send(ana, chatId, "x".repeat(500)).get("status").asString()).isEqualTo("SUCCESS");
        assertFailure(send(ana, chatId, "x".repeat(501)), "message too long");
    }

    @Test
    void refusesTheThirtyFirstInAMinute() throws Exception {
        TestClient ana = connect("d5-ana");
        long chatId = createChat(ana, "d5-bob");           // counts too
        for (int i = 0; i < 29; i++) {
            assertThat(send(ana, chatId, "hi").get("status").asString()).isEqualTo("SUCCESS");
        }
        assertFailure(send(ana, chatId, "hi"), "too fast, wait a minute");
        TestClient bob = connect("d5-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
    }

    @Test
    void acksAndPongsAreNotCounted() throws Exception {
        TestClient ana = connect("d6-ana");
        long chatId = createChat(ana, "d6-bob");
        for (int i = 0; i < 40; i++) {
            ana.send("{\"type\":\"ack\",\"messageId\":1}");
            ana.send("{\"type\":\"pong\"}");
        }
        assertThat(send(ana, chatId, "hi").get("status").asString()).isEqualTo("SUCCESS");
    }

    @Test
    void refusesToStoreMoreWhenFull() throws Exception {
        TestClient ana = connect("d7-ana");
        long chatId = createChat(ana, "d7-bob");
        limits.recount();
        long stored = db.sql("select (select count(*) from message) + (select count(*) from chat)")
                .query(Long.class).single();
        limits.maxStored = stored + 1;
        assertThat(send(ana, chatId, "the last one").get("status").asString()).isEqualTo("SUCCESS");
        assertFailure(send(ana, chatId, "hi"), "the demo is full, try again later");
        ana.send("{\"type\":\"createChat\",\"participants\":[\"d7-carol\"]}");
        assertFailure(ana.next(), "the demo is full, try again later");
    }

    @Test
    void refusesLongNamesInAChat() throws Exception {
        TestClient ana = connect("d8-ana");
        String longName = "x".repeat(41);
        ana.send("{\"type\":\"createChat\",\"participants\":[\"" + longName + "\"]}");
        assertFailure(ana.next(), "name too long");
        ana.send("{\"type\":\"createChat\",\"participants\":[\"d8-bob\"],\"name\":\"" + longName + "\"}");
        assertFailure(ana.next(), "name too long");
    }

    @Test
    void theCreatorCountsAsOneOfTheTen() throws Exception {
        TestClient ana = connect("e2-ana");
        ana.send("{\"type\":\"createChat\",\"participants\":[1,2,3,4,5,6,7,8,9,10]}");
        assertFailure(ana.next(), "too many participants");
        ana.send("{\"type\":\"createChat\",\"participants\":[1,2,3,4,5,6,7,8,9,\"e2-ana\"]}");
        assertThat(ana.next().get("status").asString()).isEqualTo("SUCCESS");
    }

    @Test
    void cleanupDeletesOldChatsAndKeepsNewOnes() {
        long old = store.createChat("d9-ana", "old", List.of("d9-bob")).chatId();
        long fresh = store.createChat("d9-ana", "new", List.of("d9-carol")).chatId();
        store.saveMessage("d9-ana", "main", old, "hi");
        store.saveMessage("d9-ana", "main", fresh, "hi");
        store.addClient("d9-ana", "main");
        store.addClient("d9-bob", "main");
        OffsetDateTime twoDaysAgo = OffsetDateTime.now().minusDays(2);
        db.sql("update chat set created_at = ? where id = ?").params(twoDaysAgo, old).update();
        db.sql("update message set created_at = ? where chat_id = ?").params(twoDaysAgo, old).update();
        db.sql("update client set created_at = ? where user_id like 'd9-%'").param(twoDaysAgo).update();
        db.sql("insert into last_seen values ('d9-bob', ?), ('d9-ana', now())").param(twoDaysAgo).update();

        cleanup.deleteOlderThan(OffsetDateTime.now().minusDays(1));

        assertThat(chatRows(old)).containsExactly(0L, 0L, 0L, 0L);
        assertThat(chatRows(fresh)).containsExactly(1L, 2L, 1L, 1L);
        assertThat(rows("client", "d9-bob")).as("in no chat any more").isZero();
        assertThat(rows("client", "d9-ana")).as("still in a chat").isOne();
        assertThat(rows("last_seen", "d9-bob")).isZero();
        assertThat(rows("last_seen", "d9-ana")).isOne();
    }

    /** What counts is the message's age: somebody still writes in this old chat. */
    @Test
    void cleanupKeepsAnOldChatInUse() {
        long chatId = store.createChat("e1-ana", "old", List.of("e1-bob")).chatId();
        long oldMessage = store.saveMessage("e1-ana", "main", chatId, "from yesterday").messageId();
        store.saveMessage("e1-ana", "main", chatId, "from now");
        OffsetDateTime twoDaysAgo = OffsetDateTime.now().minusDays(2);
        db.sql("update chat set created_at = ? where id = ?").params(twoDaysAgo, chatId).update();
        db.sql("update message set created_at = ? where id = ?").params(twoDaysAgo, oldMessage).update();

        cleanup.deleteOlderThan(OffsetDateTime.now().minusDays(1));

        assertThat(chatRows(chatId)).containsExactly(1L, 2L, 1L, 1L);
        assertThat(count("select count(*) from message where id = ?", oldMessage)).isZero();
    }

    /** Somebody writes in an old chat during the cleanup: the chat goes or stays, but never without its people. */
    @Test
    void cleanupNeverLeavesAChatWithoutPeople() throws Exception {
        long chatId = store.createChat("e3-ana", "old", List.of("e3-bob")).chatId();
        db.sql("update chat set created_at = ? where id = ?").params(OffsetDateTime.now().minusDays(2), chatId).update();

        CompletableFuture<Void> cleaning = new CompletableFuture<>();
        CompletableFuture<Void> writing = new CompletableFuture<>();
        transaction.executeWithoutResult(status -> {
            // Stops the cleanup halfway, where it deletes the participants.
            db.sql("select user_id from chat_participant where chat_id = ? for update").param(chatId)
                    .query(String.class).list();
            cleaning.completeAsync(() -> {
                cleanup.deleteOlderThan(OffsetDateTime.now().minusDays(1));
                return null;
            });
            awaitWaiting(1, cleaning);
            writing.completeAsync(() -> {
                store.saveMessage("e3-ana", "main", chatId, "hi");
                return null;
            });
            awaitWaiting(2, writing);
        });
        cleaning.get(10, TimeUnit.SECONDS);
        writing.handle((ok, e) -> null).get(10, TimeUnit.SECONDS);     // may fail: no SUCCESS, nothing promised

        long chats = count("select count(*) from chat where id = ?", chatId);
        assertThat(count("select count(*) from chat_participant where chat_id = ?", chatId)).isEqualTo(2 * chats);
    }

    /** Until n statements wait for a lock, or this one is done. */
    void awaitWaiting(int n, CompletableFuture<?> or) {
        try {
            ChatServerTest.await(() -> or.isDone() || db.sql("""
                    select count(*) from pg_stat_activity
                    where datname = current_database() and wait_event_type = 'Lock'""")
                    .query(Long.class).single() >= n);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Without it Postgres reads all of inbox_entry for every message deleted: 20 s for 50,000. */
    @Test
    void cleanupHasItsIndex() {
        assertThat(count("select count(*) from pg_indexes where indexname = ?", "demo_inbox_entry_message")).isOne();
    }

    /** Rows in chat, chat_participant, message, inbox_entry. */
    List<Long> chatRows(long chatId) {
        return List.of(
                count("select count(*) from chat where id = ?", chatId),
                count("select count(*) from chat_participant where chat_id = ?", chatId),
                count("select count(*) from message where chat_id = ?", chatId),
                count("select count(*) from inbox_entry i join message m on m.id = i.message_id where m.chat_id = ?", chatId));
    }

    long rows(String table, String userId) {
        return count("select count(*) from " + table + " where user_id = ?", userId);
    }

    long count(String sql, Object param) {
        return db.sql(sql).param(param).query(Long.class).single();
    }

    TestClient connect(String client) throws InterruptedException {
        return new TestClient(http, port, client, json).awaitSynced();
    }

    static long createChat(TestClient creator, String other) throws InterruptedException {
        creator.send("{\"type\":\"createChat\",\"participants\":[\"" + other + "\"]}");
        return creator.next().get("chatId").asLong();
    }

    static JsonNode send(TestClient sender, long chatId, String body) throws InterruptedException {
        sender.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"" + body + "\"}");
        return sender.next();
    }

    static void assertFailure(JsonNode reply, String reason) {
        assertThat(reply.get("status").asString()).isEqualTo("FAILURE");
        assertThat(reply.get("reason").asString()).isEqualTo(reason);
    }
}

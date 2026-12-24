package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real app on a random port, real Postgres, real WebSocket clients. DELIVERY=inbox (the default). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class ChatServerTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient db;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void onlineUsersChat() throws Exception {
        TestClient alice = connect("t1-alice");
        TestClient bob = connect("t1-bob");

        alice.send("{\"type\":\"createChat\",\"participants\":[\"t1-bob\"],\"name\":\"trip\"}");
        JsonNode created = alice.next();
        assertThat(created.get("status").asString()).isEqualTo("SUCCESS");
        long chatId = created.get("chatId").asLong();

        JsonNode update = bob.next();
        assertThat(update.get("type").asString()).isEqualTo("chatUpdate");
        assertThat(update.get("chatId").asLong()).isEqualTo(chatId);

        alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
        JsonNode stored = alice.next();
        assertThat(stored.get("status").asString()).isEqualTo("SUCCESS");
        long messageId = stored.get("messageId").asLong();

        JsonNode msg = bob.next();
        assertThat(msg.get("type").asString()).isEqualTo("newMessage");
        assertThat(msg.get("messageId").asLong()).isEqualTo(messageId);
        assertThat(msg.get("senderId").asString()).isEqualTo("t1-alice");
        assertThat(msg.get("body").asString()).isEqualTo("hi");

        // SUCCESS means the row is committed.
        assertThat(db.sql("select body from message where id = ?").param(messageId)
                .query(String.class).single()).isEqualTo("hi");
    }

    /**
     * Step 3 showed this message lost. Step 4 (DELIVERY=inbox, the default): bob was offline
     * at send time and gets it on connect, from his inbox.
     */
    @Test
    void offlineRecipientGetsTheMessageOnConnect() throws Exception {
        TestClient alice = connect("t4-alice");
        long chatId = createChat(alice, "t4-bob");
        long messageId = send(alice, chatId, "see you at 8");
        assertThat(inboxRows("t4-bob")).isEqualTo(1);

        TestClient bob = connect("t4-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        JsonNode msg = bob.next();
        assertThat(msg.get("type").asString()).isEqualTo("newMessage");
        assertThat(msg.get("messageId").asLong()).isEqualTo(messageId);
        assertThat(msg.get("body").asString()).isEqualTo("see you at 8");
        assertThat(msg.has("seq")).as("no seq with DELIVERY=inbox").isFalse();
    }

    /** Pushed is not delivered: only the client's ack deletes the inbox row. */
    @Test
    void withoutAckTheMessageComesAgain() throws Exception {
        TestClient alice = connect("t5-alice");
        long chatId = createChat(alice, "t5-bob");
        long messageId = send(alice, chatId, "hi");

        TestClient bob = connect("t5-bob");
        bob.next();                                        // chatUpdate
        assertThat(bob.next().get("messageId").asLong()).isEqualTo(messageId);
        bob.close();                                       // gone before acking

        bob = connect("t5-bob");
        bob.next();                                        // chatUpdate
        assertThat(bob.next().get("messageId").asLong()).as("pushed again").isEqualTo(messageId);
        bob.send("{\"type\":\"ack\",\"messageId\":" + messageId + "}");
        await(() -> inboxRows("t5-bob") == 0);
        bob.close();

        bob = connect("t5-bob");
        bob.next();                                        // chatUpdate
        bob.expectNothing();
    }

    long createChat(TestClient creator, String other) throws InterruptedException {
        creator.send("{\"type\":\"createChat\",\"participants\":[\"" + other + "\"],\"name\":\"x\"}");
        return creator.next().get("chatId").asLong();
    }

    long send(TestClient sender, long chatId, String body) throws InterruptedException {
        sender.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"" + body + "\"}");
        JsonNode stored = sender.next();
        assertThat(stored.get("status").asString()).isEqualTo("SUCCESS");
        return stored.get("messageId").asLong();
    }

    long inboxRows(String userId) {
        return db.sql("select count(*) from inbox_entry where user_id = ?").param(userId)
                .query(Long.class).single();
    }

    /** ack has no reply, so wait (up to 5 s) until the database shows it. */
    static void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 50 && !condition.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("within 5 s").isTrue();
    }

    @Test
    void outsidersAndUnknownChatsGetFailure() throws Exception {
        TestClient alice = connect("t2-alice");
        TestClient eve = connect("t2-eve");

        alice.send("{\"type\":\"createChat\",\"participants\":[\"t2-bob\"],\"name\":\"x\"}");
        long chatId = alice.next().get("chatId").asLong();

        eve.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"let me in\"}");
        assertThat(eve.next().get("reason").asString()).isEqualTo("not a participant");

        eve.send("{\"type\":\"sendMessage\",\"chatId\":999999,\"body\":\"hi\"}");
        assertThat(eve.next().get("reason").asString()).isEqualTo("chat not found");
    }

    @Test
    void moreThan100ParticipantsIsRejected() throws Exception {
        TestClient alice = connect("t3-alice");
        StringBuilder users = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            users.append(i == 0 ? "" : ",").append("\"u").append(i).append('"');
        }
        alice.send("{\"type\":\"createChat\",\"participants\":[" + users + "],\"name\":\"big\"}");
        JsonNode reply = alice.next();
        assertThat(reply.get("status").asString()).isEqualTo("FAILURE");
        assertThat(reply.get("reason").asString()).isEqualTo("too many participants");
    }

    @Test
    void handshakeWithoutUserIdIs400() {
        assertThatThrownBy(() -> http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
                }).join())
                .isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e.getCause())
                        .getResponse().statusCode()).isEqualTo(400));
    }

    @Test
    void healthIsUp() throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(json.readTree(res.body()).get("status").asString()).isEqualTo("UP");
    }

    TestClient connect(String userId) {
        return new TestClient(http, port, userId, json);
    }
}

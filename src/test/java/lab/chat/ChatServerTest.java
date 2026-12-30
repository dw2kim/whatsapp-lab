package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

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

    @Autowired
    ChatStore store;

    @Autowired
    ChatSocketHandler handler;

    @Autowired
    Router router;

    @Autowired
    UserSeqs userSeqs;

    @Autowired
    RedisConnectionFactory redis;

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
        alice.expectNothing();                             // SUCCESS comes before the push: let that pass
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
        alice.expectNothing();                             // SUCCESS comes before the push: let that pass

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

    /** The web demo's names: bob#4821 has to be sent as bob%234821, and Korean letters are encoded too. */
    @Test
    void idsAreDecoded() throws Exception {
        TestClient ana = connect("n1-ana%234821");
        TestClient min = connect("n1-%EB%AF%BC");
        ana.send("{\"type\":\"createChat\",\"participants\":[\"n1-\uBBFC\"],\"name\":\"x\"}");
        JsonNode update = min.next();
        assertThat(update.get("type").asString()).isEqualTo("chatUpdate");
        assertThat(update.get("participants").valueStream().map(JsonNode::asString))
                .containsExactlyInAnyOrder("n1-ana#4821", "n1-\uBBFC");
    }

    /** Not an escape, not UTF-8, and a character Postgres cannot store. java.net.URI refuses %zz, so by hand. */
    @ParameterizedTest
    @ValueSource(strings = {"userId=%zz", "userId=a%00", "userId=n2-ana&clientId=%zz",
            "userId=a%FF", "userId=a&other=%zz", "userId=a&userId=%zz"})
    void brokenIdIsRefused(String query) throws Exception {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write("""
                    GET /ws?QUERY HTTP/1.1
                    Host: localhost
                    Connection: Upgrade
                    Upgrade: websocket
                    Sec-WebSocket-Version: 13
                    Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==

                    """.replace("QUERY", query).replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII));
            var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            assertThat(reader.readLine()).startsWith("HTTP/1.1 400");
        }
    }

    /** Waits for "synced": the socket opens a moment before the server knows the client. */
    TestClient connect(String userId) throws InterruptedException {
        return new TestClient(http, port, userId, json).awaitSynced();
    }

    /** Alice's network dies right after the commit. She gets no SUCCESS, but bob is still told. */
    @Test
    void messageIsPushedAndCountedEvenIfTheSenderIsGone() throws Exception {
        long chatId = store.createChat("t8-alice", "x", List.of("t8-bob")).chatId();
        TestClient bob = connect("t8-bob");
        bob.next();                                        // chatUpdate
        WebSocketSession alice = mock(WebSocketSession.class);
        when(alice.isOpen()).thenReturn(true);
        when(alice.getAttributes()).thenReturn(new HashMap<>(Map.of(
                ChatSocketHandler.USER_ID, "t8-alice", ChatSocketHandler.CLIENT_ID, "main")));
        handler.afterConnectionEstablished(alice);
        doThrow(new IOException("connection reset")).when(alice).sendMessage(any());

        assertThatThrownBy(() -> handler.handleMessage(alice, new TextMessage(
                "{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}")))
                .isInstanceOf(IOException.class);

        JsonNode msg = bob.next();
        assertThat(msg.get("body").asString()).isEqualTo("hi");
        assertThat(msg.get("userSeq").asLong()).isEqualTo(1);
    }

    /** One shared connection for all counting, not a new one per message. */
    @Test
    void countingDoesNotOpenRedisConnections() {
        assertThat(userSeqs.next(List.of("t9-bob", "t9-carol"))).containsEntry("t9-carol", 1L);
        long before = redisConnectionsEver();
        for (int i = 0; i < 50; i++) {
            userSeqs.next(List.of("t9-bob", "t9-carol"));
        }
        assertThat(redisConnectionsEver() - before).isLessThan(5);
        assertThat(userSeqs.current(List.of("t9-bob", "t9-carol", "t9-new")))
                .isEqualTo(Map.of("t9-bob", 51L, "t9-carol", 51L, "t9-new", 0L));
    }

    /** Live pushes from other threads hold the socket; the inbox must wait, not fill the buffer. */
    @Test
    void livePushesDuringABigSyncDoNotOverflowTheBuffer() throws Exception {
        int messages = 1_000;
        long chatId = store.createChat("t10-alice", "x", List.of("t10-bob")).chatId();
        TestClient bob = new TestClient(http, port, "t10-bob", json, 3).awaitSynced();
        bob.next();                                        // chatUpdate
        for (int i = 0; i < messages; i++) {
            store.saveMessage("t10-alice", "main", chatId, "x".repeat(5_000));
        }
        Thread live = Thread.ofVirtual().start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                router.push("t10-bob", "{\"type\":\"live\"}");
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
        });
        try {
            bob.send("{\"type\":\"sync\"}");
            for (int got = 0; got < messages; ) {
                if (bob.next().get("type").asString().equals("newMessage")) {
                    got++;
                }
            }
            assertThat(bob.closed()).isNotDone();
        } finally {
            live.interrupt();
        }
    }

    long redisConnectionsEver() {
        try (RedisConnection connection = redis.getConnection()) {
            return Long.parseLong(connection.serverCommands().info("stats").getProperty("total_connections_received"));
        }
    }
}

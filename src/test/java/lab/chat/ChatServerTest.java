package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real app on a random port, real Postgres, real WebSocket clients. Everyone stays online. */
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
        Client alice = connect("t1-alice");
        Client bob = connect("t1-bob");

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
     * Step 3, the break, on purpose: SUCCESS, row committed, and still lost. Bob was offline
     * at send time, and nothing is sent to him when he connects. Step 4 flips this test.
     */
    @Test
    void offlineRecipientNeverGetsTheMessage() throws Exception {
        Client alice = connect("t4-alice");

        alice.send("{\"type\":\"createChat\",\"participants\":[\"t4-bob\"],\"name\":\"trip\"}");
        long chatId = alice.next().get("chatId").asLong();

        alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"see you at 8\"}");
        JsonNode stored = alice.next();
        assertThat(stored.get("status").asString()).isEqualTo("SUCCESS");
        long messageId = stored.get("messageId").asLong();
        assertThat(db.sql("select count(*) from message where id = ?").param(messageId)
                .query(Long.class).single()).isEqualTo(1);

        Client bob = connect("t4-bob");
        assertThat(bob.inbox.poll(1, TimeUnit.SECONDS)).as("anything for bob on connect").isNull();
    }

    @Test
    void outsidersAndUnknownChatsGetFailure() throws Exception {
        Client alice = connect("t2-alice");
        Client eve = connect("t2-eve");

        alice.send("{\"type\":\"createChat\",\"participants\":[\"t2-bob\"],\"name\":\"x\"}");
        long chatId = alice.next().get("chatId").asLong();

        eve.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"let me in\"}");
        assertThat(eve.next().get("reason").asString()).isEqualTo("not a participant");

        eve.send("{\"type\":\"sendMessage\",\"chatId\":999999,\"body\":\"hi\"}");
        assertThat(eve.next().get("reason").asString()).isEqualTo("chat not found");
    }

    @Test
    void moreThan100ParticipantsIsRejected() throws Exception {
        Client alice = connect("t3-alice");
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

    Client connect(String userId) {
        Client c = new Client();
        c.ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?userId=" + userId), c)
                .join();
        return c;
    }

    /** A tiny test client: collects every JSON message the server sends. */
    class Client implements WebSocket.Listener {
        WebSocket ws;
        final BlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        final StringBuilder partial = new StringBuilder();

        void send(String text) {
            ws.sendText(text, true).join();
        }

        JsonNode next() throws InterruptedException {
            String text = inbox.poll(5, TimeUnit.SECONDS);
            assertThat(text).as("a message within 5 s").isNotNull();
            return json.readTree(text);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                inbox.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }
    }
}

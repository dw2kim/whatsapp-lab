package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 7: Pub/Sub drops every push, and the clients stay connected. Ping every second. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"lab.pubsub.drop=1", "lab.heartbeat.every=1s", "lab.heartbeat.pong-within=1s"})
@Import(TestcontainersConfig.class)
class DroppedPushTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    final HttpClient http = HttpClient.newHttpClient();

    /** The ping says "you should be at 1", bob is at 0, so he asks for what he missed. */
    @Test
    void clientThatComparesNumbersGetsItWithoutReconnecting() throws Exception {
        TestClient alice = connect("d1-alice");
        TestClient bob = connect("d1-bob");
        bob.syncWhenBehind();
        long chatId = createChat(alice, "d1-bob");

        for (int i = 0; i < 2; i++) {                      // twice: after a sync he can fall behind again
            long messageId = send(alice, chatId);
            JsonNode msg = bob.next();
            assertThat(msg.get("messageId").asLong()).isEqualTo(messageId);
            bob.send("{\"type\":\"ack\",\"messageId\":" + messageId + "}");
        }
        assertThat(bob.closed()).isNotDone();

        int syncs = bob.syncs();
        Thread.sleep(3_000);                               // several pings
        assertThat(bob.syncs()).as("up to date, so nothing to ask for").isEqualTo(syncs);
    }

    /** Bob has two windows open. The old one must not fetch, and ack away, what the new one needs. */
    @Test
    void onlyTheNewestSocketIsToldToSync() throws Exception {
        TestClient alice = connect("d3-alice");
        TestClient oldBob = connect("d3-bob");
        oldBob.syncWhenBehind();
        TestClient newBob = connect("d3-bob");
        newBob.syncWhenBehind();
        long chatId = createChat(alice, "d3-bob");
        long messageId = send(alice, chatId);

        assertThat(newBob.next().get("messageId").asLong()).isEqualTo(messageId);
        oldBob.expectNothing();
        assertThat(oldBob.syncs()).isZero();
        assertThat(oldBob.closed()).as("still pinged, still open").isNotDone();
    }

    /** The break: bob answers every ping, so heartbeats (step 6) see nothing wrong. */
    @Test
    void clientThatIgnoresTheNumberHearsNothingUntilItReconnects() throws Exception {
        TestClient alice = connect("d2-alice");
        TestClient bob = connect("d2-bob");
        long chatId = createChat(alice, "d2-bob");
        long messageId = send(alice, chatId);
        Thread.sleep(3_000);
        bob.expectNothing();
        assertThat(bob.closed()).isNotDone();

        bob = connect("d2-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        assertThat(bob.next().get("messageId").asLong()).isEqualTo(messageId);
    }

    TestClient connect(String userId) throws InterruptedException {
        return new TestClient(http, port, userId, json).awaitSynced();
    }

    long createChat(TestClient creator, String other) throws InterruptedException {
        creator.send("{\"type\":\"createChat\",\"participants\":[\"" + other + "\"],\"name\":\"x\"}");
        return creator.next().get("chatId").asLong();
    }

    long send(TestClient sender, long chatId) throws InterruptedException {
        sender.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
        return sender.next().get("messageId").asLong();
    }
}

package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.socket.WebSocketSession;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 6, with short times: ping every second, one second to answer. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"lab.heartbeat.every=1s", "lab.heartbeat.pong-within=1s"})
@Import(TestcontainersConfig.class)
class HeartbeatsTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    ChatStore store;

    @Autowired
    Router router;

    @Autowired
    StringRedisTemplate redis;

    final HttpClient http = HttpClient.newHttpClient();

    /** Bob's message is safe in his inbox, and once he is disconnected he can come back for it. */
    @Test
    void silentClientIsDisconnectedAndCatchesUp() throws Exception {
        TestClient alice = connect("h1-alice");
        TestClient bob = connect("h1-bob");
        alice.send("{\"type\":\"createChat\",\"participants\":[\"h1-bob\"],\"name\":\"x\"}");
        long chatId = alice.next().get("chatId").asLong();
        bob.goSilent();
        alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
        long messageId = alice.next().get("messageId").asLong();

        assertThat(bob.closed().get(5, TimeUnit.SECONDS)).isEqualTo(4500);

        bob = connect("h1-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        JsonNode msg = bob.next();
        assertThat(msg.get("messageId").asLong()).isEqualTo(messageId);
    }

    @Test
    void answeringClientStaysConnected() throws Exception {
        TestClient carol = connect("h2-carol");
        Thread.sleep(4_000);                               // several rounds
        assertThat(carol.closed()).isNotDone();
    }

    /** The old socket is not in the user -> socket map any more, but it must not leak. */
    @Test
    void replacedSilentSocketIsClosedAndTheNewOneStays() throws Exception {
        TestClient oldDave = connect("h3-dave");
        oldDave.goSilent();
        TestClient newDave = connect("h3-dave");
        assertThat(oldDave.closed().get(5, TimeUnit.SECONDS)).isEqualTo(4500);
        assertThat(newDave.closed()).isNotDone();
    }

    /**
     * The server reads nothing from bob while it pushes his inbox, so it cannot see his pongs.
     * It must not close him for that: he would be cut off again on every reconnect.
     */
    @Test
    void slowClientWithABigInboxGetsAllOfIt() throws Exception {
        int messages = 2_000;
        long chatId = store.createChat("h4-alice", "x", List.of("h4-bob")).chatId();
        String body = "x".repeat(5_000);
        for (int i = 0; i < messages; i++) {
            store.saveMessage("h4-alice", "main", chatId, body);
        }

        TestClient bob = new TestClient(http, port, "h4-bob", json, 3);   // 3 ms each: 6 s in all
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        for (int i = 0; i < messages; i++) {
            long messageId = bob.next().get("messageId").asLong();
            bob.send("{\"type\":\"ack\",\"messageId\":" + messageId + "}");
        }
        assertThat(bob.closed()).isNotDone();
    }

    /** The same while he is connected and asks for his inbox (step 7). */
    @Test
    void slowClientIsNotClosedDuringABigSync() throws Exception {
        int messages = 2_000;
        long chatId = store.createChat("h6-alice", "x", List.of("h6-bob")).chatId();
        TestClient bob = new TestClient(http, port, "h6-bob", json, 3).awaitSynced();
        bob.next();                                        // chatUpdate
        for (int i = 0; i < messages; i++) {
            store.saveMessage("h6-alice", "main", chatId, "x".repeat(5_000));
        }
        bob.send("{\"type\":\"sync\"}");
        for (int i = 0; i < messages; i++) {
            long messageId = bob.next().get("messageId").asLong();
            bob.send("{\"type\":\"ack\",\"messageId\":" + messageId + "}");
        }
        assertThat(bob.closed()).isNotDone();
    }

    /**
     * Step 7: Redis restarts empty and the counter climbs back to bob's number before the next
     * ping. The totals match again, but numbers 1 and 2 after "synced 2" give it away.
     */
    @Test
    void restartedCounterDoesNotHideAMissedMessage() throws Exception {
        long chatId = store.createChat("h7-alice", "x", List.of("h7-bob")).chatId();
        redis.opsForValue().set("seq:h7-bob", "2");
        TestClient bob = connect("h7-bob").awaitSynced();
        bob.syncWhenBehind();
        bob.next();                                        // chatUpdate
        TestClient alice = connect("h7-alice").awaitSynced();
        alice.next();                                      // chatUpdate

        long missed = store.saveMessage("h7-alice", "main", chatId, "not counted, not pushed").messageId();
        redis.delete("seq:h7-bob");                        // second: a ping right now makes bob sync, and he must find it
        for (int i = 0; i < 2; i++) {
            alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
        }
        for (int i = 0; i < 6; i++) {                      // the two live ones come again with the sync
            if (bob.next().get("messageId").asLong() == missed) {
                return;
            }
        }
        fail("bob never got the missed message");
    }

    /** An old socket that died while waiting to register must not take the new one's place. */
    @Test
    void closedSocketDoesNotReplaceTheLiveOne() throws Exception {
        WebSocketSession live = mock(WebSocketSession.class);
        when(live.isOpen()).thenReturn(true);
        WebSocketSession dead = mock(WebSocketSession.class);   // isOpen() is false
        router.register("h5-erin", "main", live);
        try {
            router.register("h5-erin", "main", dead);
            router.push("h5-erin", "hi");
            verify(live, timeout(5_000)).sendMessage(any());
        } finally {
            router.unregister("h5-erin", "main", dead);
            router.unregister("h5-erin", "main", live);
        }
    }

    TestClient connect(String userId) {
        return new TestClient(http, port, userId, json);
    }
}

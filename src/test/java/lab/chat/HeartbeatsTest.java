package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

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

    TestClient connect(String userId) {
        return new TestClient(http, port, userId, json);
    }
}

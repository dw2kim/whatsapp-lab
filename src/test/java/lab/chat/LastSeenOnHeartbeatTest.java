package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import lab.TestcontainersConfig;
import tools.jackson.databind.json.JsonMapper;

/** Step 9, the break: LAST_SEEN=heartbeat writes on every pong, for as long as bob is online. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"lab.last-seen=heartbeat", "lab.heartbeat.every=1s", "lab.heartbeat.pong-within=1s"})
@Import(TestcontainersConfig.class)
class LastSeenOnHeartbeatTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    LastSeen lastSeen;

    @Test
    void everyPongIsAWrite() throws Exception {
        new TestClient(HttpClient.newHttpClient(), port, "w1-bob", json).awaitSynced();
        ChatServerTest.await(() -> lastSeen.stored("w1-bob") != null);
        var first = lastSeen.stored("w1-bob");
        ChatServerTest.await(() -> lastSeen.stored("w1-bob").isAfter(first));
    }
}

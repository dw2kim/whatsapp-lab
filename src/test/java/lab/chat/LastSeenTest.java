package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.time.OffsetDateTime;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 9, LAST_SEEN=disconnect (the default). Pings every second, so that a write per pong would show. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"lab.heartbeat.every=1s", "lab.heartbeat.pong-within=1s"})
@Import(TestcontainersConfig.class)
class LastSeenTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    LastSeen lastSeen;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void onlineFirstThenTheTimeOfTheDisconnect() throws Exception {
        TestClient alice = connect("v1-alice");
        TestClient bob = connect("v1-bob");
        assertThat(ask(alice, "v1-bob")).isEqualTo("ONLINE");

        OffsetDateTime before = OffsetDateTime.now();
        bob.close();
        awaitOffline(alice, "v1-bob");
        assertThat(OffsetDateTime.parse(ask(alice, "v1-bob")))
                .isBetween(before.minusSeconds(1), OffsetDateTime.now().plusSeconds(1));
    }

    /** The point of the step: bob is online for 3 pings, and nothing is written. */
    @Test
    void nothingIsWrittenWhileConnected() throws Exception {
        TestClient bob = connect("v2-bob");
        Thread.sleep(3_500);
        assertThat(bob.closed()).isNotDone();
        assertThat(lastSeen.stored("v2-bob")).isNull();
    }

    @Test
    void stillOnlineOnTheOtherDevice() throws Exception {
        TestClient alice = connect("v3-alice");
        TestClient phone = connect("v3-bob/phone");
        connect("v3-bob/laptop");
        phone.close();
        ChatServerTest.await(() -> lastSeen.stored("v3-bob") != null);
        assertThat(ask(alice, "v3-bob")).isEqualTo("ONLINE");
    }

    /** A phone in a tunnel never says goodbye. The heartbeat (step 6) closes it, and that counts. */
    @Test
    void silentClientIsSeenLastWhenTheServerClosesIt() throws Exception {
        TestClient alice = connect("v4-alice");
        TestClient bob = connect("v4-bob");
        bob.goSilent();
        assertThat(ask(alice, "v4-bob")).as("nobody noticed yet").isEqualTo("ONLINE");
        assertThat(bob.closed().get(5, TimeUnit.SECONDS)).isEqualTo(4500);
        awaitOffline(alice, "v4-bob");
        assertThat(ask(alice, "v4-bob")).isNotNull();
    }

    /** Two servers report bob's disconnects, and the older one arrives last. */
    @Test
    void anOlderTimeNeverReplacesANewerOne() {
        OffsetDateTime newer = OffsetDateTime.parse("2026-01-01T12:00:00Z");
        lastSeen.write("v5-bob", newer);
        lastSeen.write("v5-bob", newer.minusMinutes(5));
        assertThat(lastSeen.stored("v5-bob")).isEqualTo(newer);
        lastSeen.write("v5-bob", newer.plusMinutes(5));
        assertThat(lastSeen.stored("v5-bob")).isEqualTo(newer.plusMinutes(5));
    }

    @Test
    void neverSeenAndNobodyNamed() throws Exception {
        TestClient alice = connect("v6-alice");
        assertThat(ask(alice, "v6-nobody")).isNull();

        alice.send("{\"type\":\"getLastSeen\"}");
        assertThat(alice.next().get("reason").asString()).isEqualTo("targetUserId missing");
    }

    TestClient connect(String client) throws InterruptedException {
        return new TestClient(http, port, client, json).awaitSynced();
    }

    /** "ONLINE", a time, or null for never seen. */
    static String ask(TestClient client, String userId) throws InterruptedException {
        client.send("{\"type\":\"getLastSeen\",\"targetUserId\":\"" + userId + "\"}");
        JsonNode reply = client.next();
        assertThat(reply.get("status").asString()).isEqualTo("SUCCESS");
        assertThat(reply.get("targetUserId").asString()).isEqualTo(userId);
        return reply.get("lastSeen").isNull() ? null : reply.get("lastSeen").asString();
    }

    static void awaitOffline(TestClient client, String userId) throws InterruptedException {
        for (int i = 0; i < 50 && "ONLINE".equals(ask(client, userId)); i++) {
            Thread.sleep(100);
        }
        assertThat(ask(client, userId)).as("offline within 5 s").isNotEqualTo("ONLINE");
    }
}

package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Option B: DELIVERY=cursor. Messages get a seq per chat; the client syncs after its cursor. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "lab.delivery=cursor")
@Import(TestcontainersConfig.class)
class CursorDeliveryTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient db;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void offlineRecipientSyncsAfterItsCursor() throws Exception {
        TestClient alice = connect("c1-alice");
        alice.send("{\"type\":\"createChat\",\"participants\":[\"c1-bob\"],\"name\":\"trip\"}");
        long chatId = alice.next().get("chatId").asLong();
        for (String body : List.of("one", "two", "three")) {
            alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"" + body + "\"}");
            assertThat(alice.next().get("status").asString()).isEqualTo("SUCCESS");
        }
        alice.expectNothing();                             // SUCCESS comes before the push: let that pass

        TestClient bob = connect("c1-bob");
        JsonNode update = bob.next();
        assertThat(update.get("type").asString()).isEqualTo("chatUpdate");
        assertThat(update.get("chatId").asLong()).isEqualTo(chatId);
        bob.expectNothing();                               // nothing is pushed until bob asks

        bob.send("{\"type\":\"sync\",\"chatId\":" + chatId + ",\"afterSeq\":0}");
        for (long seq = 1; seq <= 3; seq++) {
            assertThat(bob.next().get("seq").asLong()).isEqualTo(seq);
        }

        bob.send("{\"type\":\"sync\",\"chatId\":" + chatId + ",\"afterSeq\":2}");
        JsonNode third = bob.next();
        assertThat(third.get("seq").asLong()).isEqualTo(3);
        assertThat(third.get("body").asString()).isEqualTo("three");
        bob.expectNothing();

        assertThat(db.sql("select count(*) from inbox_entry").query(Long.class).single())
                .as("option B writes no inbox rows").isZero();
    }

    @Test
    void outsiderCannotSync() throws Exception {
        TestClient alice = connect("c2-alice");
        alice.send("{\"type\":\"createChat\",\"participants\":[\"c2-bob\"],\"name\":\"x\"}");
        long chatId = alice.next().get("chatId").asLong();

        TestClient eve = connect("c2-eve");
        eve.send("{\"type\":\"sync\",\"chatId\":" + chatId + ",\"afterSeq\":0}");
        assertThat(eve.next().get("reason").asString()).isEqualTo("not a participant");
    }

    /** 10 senders, 10 messages each, all at once, one chat: seq must be exactly 1..100. */
    @Test
    void concurrentSendersGetGaplessSeq() throws Exception {
        List<String> users = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            users.add("c3-u" + i);
        }
        List<TestClient> clients = users.stream().map(this::connect).toList();
        StringBuilder others = new StringBuilder();
        for (String u : users.subList(1, users.size())) {
            others.append(others.isEmpty() ? "" : ",").append('"').append(u).append('"');
        }
        clients.get(0).send("{\"type\":\"createChat\",\"participants\":[" + others + "],\"name\":\"big\"}");
        long chatId = clients.get(0).next().get("chatId").asLong();

        for (TestClient c : clients) {
            Thread.ofVirtual().start(() -> {
                for (int i = 0; i < 10; i++) {
                    c.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"m\"}");
                }
            });
        }
        for (TestClient c : clients) {
            int replies = 0;
            while (replies < 10) {                         // replies and pushes are mixed
                JsonNode msg = c.next();
                if ("sendMessage".equals(msg.get("type").asString())) {
                    assertThat(msg.get("status").asString()).isEqualTo("SUCCESS");
                    replies++;
                }
            }
        }

        List<Long> seqs = db.sql("select seq from message where chat_id = ? order by seq")
                .param(chatId).query(Long.class).list();
        assertThat(seqs).containsExactlyElementsOf(LongStream.rangeClosed(1, 100).boxed().toList());
    }

    /** Step 8 for free: each device keeps its own cursor, so the server need not know about them. */
    @Test
    void everyDeviceSyncsFromItsOwnCursor() throws Exception {
        TestClient alice = connect("c8-alice");
        alice.send("{\"type\":\"createChat\",\"participants\":[\"c8-bob\"],\"name\":\"trip\"}");
        long chatId = alice.next().get("chatId").asLong();
        alice.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"one\"}");
        alice.next();
        alice.expectNothing();                             // SUCCESS comes before the push: let that pass
        for (String device : new String[] {"c8-bob/phone", "c8-bob/laptop"}) {
            TestClient bob = connect(device);
            bob.next();                                    // chatUpdate
            bob.send("{\"type\":\"sync\",\"chatId\":" + chatId + ",\"afterSeq\":0}");
            assertThat(bob.next().get("body").asString()).isEqualTo("one");
            bob.close();
        }
    }

    TestClient connect(String userId) {
        return new TestClient(http, port, userId, json);
    }
}

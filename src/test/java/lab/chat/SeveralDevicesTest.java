package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import lab.TestcontainersConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 8: "bob/phone" and "bob/laptop" are two clients of one user, each with its own inbox. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class SeveralDevicesTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient db;

    final HttpClient http = HttpClient.newHttpClient();

    /** The point of the step: the phone's ack says nothing about the laptop. */
    @Test
    void ackOnThePhoneDoesNotTakeItFromTheLaptop() throws Exception {
        connect("s1-bob/laptop").close();                  // known, but off now
        TestClient phone = connect("s1-bob/phone");
        TestClient alice = connect("s1-alice");
        long chatId = createChat(alice, "s1-bob");
        phone.next();                                      // chatUpdate
        long messageId = send(alice, chatId);
        assertThat(phone.next().get("messageId").asLong()).isEqualTo(messageId);
        ack(phone, messageId);
        phone.close();

        TestClient laptop = connect("s1-bob/laptop");
        laptop.next();                                     // chatUpdate
        assertThat(laptop.next().get("messageId").asLong()).isEqualTo(messageId);
        ack(laptop, messageId);
        ChatServerTest.await(() -> inboxRows("s1-bob") == 0);
    }

    /** The break: two devices that call themselves the same share one inbox, as in step 4. */
    @Test
    void devicesThatShareAnIdShareTheInbox() throws Exception {
        TestClient phone = connect("s2-bob");
        TestClient alice = connect("s2-alice");
        long chatId = createChat(alice, "s2-bob");
        phone.next();                                      // chatUpdate
        long messageId = send(alice, chatId);
        phone.next();
        ack(phone, messageId);
        ChatServerTest.await(() -> inboxRows("s2-bob") == 0);
        phone.close();

        TestClient laptop = connect("s2-bob");
        laptop.next();                                     // chatUpdate
        laptop.expectNothing();
    }

    @Test
    void bothDevicesAreOnlineAndBothGetItLive() throws Exception {
        TestClient phone = connect("s3-bob/phone");
        TestClient laptop = connect("s3-bob/laptop");
        TestClient alice = connect("s3-alice");
        long chatId = createChat(alice, "s3-bob");
        phone.next();                                      // chatUpdate
        laptop.next();
        long messageId = send(alice, chatId);
        assertThat(phone.next().get("messageId").asLong()).isEqualTo(messageId);
        assertThat(laptop.next().get("messageId").asLong()).isEqualTo(messageId);
    }

    /** Alice writes on her phone; her laptop and tablet must show it too, now or later. */
    @Test
    void sendersOtherDevicesGetItToo() throws Exception {
        connect("s4-alice/tablet").close();
        TestClient laptop = connect("s4-alice/laptop");
        TestClient phone = connect("s4-alice/phone");
        long chatId = createChat(phone, "s4-bob");
        assertThat(laptop.next().get("type").asString()).isEqualTo("chatUpdate");
        long messageId = send(phone, chatId);
        assertThat(laptop.next().get("messageId").asLong()).isEqualTo(messageId);
        phone.close();

        TestClient tablet = connect("s4-alice/tablet");
        tablet.next();                                     // chatUpdate
        assertThat(tablet.next().get("messageId").asLong()).isEqualTo(messageId);

        phone = connect("s4-alice/phone");
        phone.next();                                      // chatUpdate
        phone.expectNothing();                             // it wrote the message, nothing is waiting
    }

    /** Bob loses his phone. The laptop takes over what the phone never got. */
    @Test
    void removedDeviceHandsOverWhatItNeverGot() throws Exception {
        connect("s5-bob/phone").close();
        TestClient alice = connect("s5-alice");
        long chatId = createChat(alice, "s5-bob");
        long messageId = send(alice, chatId);              // only the phone exists yet
        alice.expectNothing();                             // SUCCESS comes before the push: let that pass

        TestClient laptop = connect("s5-bob/laptop");
        laptop.next();                                     // chatUpdate
        laptop.send("{\"type\":\"removeClient\",\"clientId\":\"phone\"}");
        assertThat(laptop.next().get("status").asString()).isEqualTo("SUCCESS");
        assertThat(laptop.next().get("messageId").asLong()).isEqualTo(messageId);
        assertThat(clients("s5-bob")).containsExactly("laptop");

        laptop.send("{\"type\":\"removeClient\",\"clientId\":\"laptop\"}");
        assertThat(laptop.next().get("reason").asString()).isEqualTo("cannot remove the client you are using");
        laptop.send("{\"type\":\"removeClient\",\"clientId\":\"phone\"}");
        assertThat(laptop.next().get("reason").asString()).isEqualTo("client not found");
    }

    @Test
    void fourthDeviceIsRefusedUntilOneIsRemoved() throws Exception {
        TestClient phone = connect("s6-bob/phone");
        connect("s6-bob/laptop");
        connect("s6-bob/tablet");
        TestClient watch = new TestClient(http, port, "s6-bob/watch", json);
        assertThat(watch.closed().get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        connect("s6-bob/tablet");                          // a known one may always come back

        phone.send("{\"type\":\"removeClient\",\"clientId\":\"tablet\"}");
        assertThat(phone.next().get("status").asString()).isEqualTo("SUCCESS");
        connect("s6-bob/watch");
        assertThat(clients("s6-bob")).containsExactly("laptop", "phone", "watch");
    }

    /** A removed phone stays connected. It must not remove the laptop: the laptop's inbox would go to nobody. */
    @Test
    void removedDeviceCannotRemoveAnother() throws Exception {
        TestClient phone = connect("s8-bob/phone");
        TestClient laptop = connect("s8-bob/laptop");
        laptop.send("{\"type\":\"removeClient\",\"clientId\":\"phone\"}");
        assertThat(laptop.next().get("status").asString()).isEqualTo("SUCCESS");

        phone.send("{\"type\":\"removeClient\",\"clientId\":\"laptop\"}");
        JsonNode reply = phone.next();
        assertThat(reply.get("status").asString()).isEqualTo("FAILURE");
        assertThat(reply.get("reason").asString()).isEqualTo("this client was removed");
        assertThat(clients("s8-bob")).containsExactly("laptop");
    }

    /** It sends before it hears that it was refused. Stored without a SUCCESS, it would be sent again. */
    @Test
    void refusedDeviceCannotSend() throws Exception {
        TestClient phone = connect("s9-alice/phone");
        connect("s9-alice/laptop");
        connect("s9-alice/tablet");
        long chatId = createChat(phone, "s9-bob");
        for (int i = 0; i < 10; i++) {
            TestClient watch = new TestClient(http, port, "s9-alice/watch", json);
            try {
                watch.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
            } catch (CompletionException e) {
                // the close was faster: this one could not even send
            }
            assertThat(watch.closed().get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        }
        Thread.sleep(500);
        assertThat(db.sql("select count(*) from message where chat_id = ?").param(chatId)
                .query(Long.class).single()).isZero();
    }

    @Test
    void limitHoldsWhenNewDevicesComeAtTheSameMoment() throws Exception {
        List<Thread> threads = IntStream.range(0, 12)
                .mapToObj(i -> Thread.ofVirtual().start(() -> new TestClient(http, port, "s7-bob/d" + i, json)))
                .toList();
        for (Thread thread : threads) {
            thread.join();
        }
        ChatServerTest.await(() -> clients("s7-bob").size() == 3);
        Thread.sleep(500);
        assertThat(clients("s7-bob")).hasSize(3);
    }

    TestClient connect(String client) throws InterruptedException {
        return new TestClient(http, port, client, json).awaitSynced();
    }

    long createChat(TestClient creator, String other) throws InterruptedException {
        creator.send("{\"type\":\"createChat\",\"participants\":[\"" + other + "\"],\"name\":\"x\"}");
        return creator.next().get("chatId").asLong();
    }

    long send(TestClient sender, long chatId) throws InterruptedException {
        sender.send("{\"type\":\"sendMessage\",\"chatId\":" + chatId + ",\"body\":\"hi\"}");
        JsonNode stored = sender.next();
        assertThat(stored.get("status").asString()).isEqualTo("SUCCESS");
        return stored.get("messageId").asLong();
    }

    void ack(TestClient client, long messageId) {
        client.send("{\"type\":\"ack\",\"messageId\":" + messageId + "}");
    }

    long inboxRows(String userId) {
        return db.sql("select count(*) from inbox_entry where user_id = ?").param(userId)
                .query(Long.class).single();
    }

    List<String> clients(String userId) {
        return db.sql("select client_id from client where user_id = ? order by client_id").param(userId)
                .query(String.class).list();
    }
}

package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.TestSocketUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import lab.LabApplication;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 5: two real app instances, one Postgres, one Redis. Alice is on A, bob on B. */
@Testcontainers
class TwoServersTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    /** On a fixed port: a random one changes when a test stops and starts Redis. */
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static {
        REDIS.setPortBindings(List.of(TestSocketUtils.findAvailableTcpPort() + ":6379"));
    }

    final HttpClient http = HttpClient.newHttpClient();
    final List<ConfigurableApplicationContext> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        servers.forEach(ConfigurableApplicationContext::close);
    }

    /** The break: SUCCESS, bob is connected, and still he hears nothing until he reconnects. */
    @Test
    void localRouteMissesUsersOnTheOtherServer() throws Exception {
        int a = startServer("local");
        int b = startServer("local");
        TestClient alice = connect(a, "l-alice");
        TestClient bob = connect(b, "l-bob");

        long chatId = createChat(alice, "l-bob");
        long messageId = send(alice, chatId, "hi");
        bob.expectNothing();
        bob.close();

        bob = connect(b, "l-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        assertThat(bob.next().get("messageId").asLong()).as("late, not lost").isEqualTo(messageId);
    }

    @Test
    void pubSubReachesUsersOnTheOtherServer() throws Exception {
        int a = startServer("pubsub");
        int b = startServer("pubsub");
        TestClient alice = connect(a, "p-alice");
        TestClient bob = connect(b, "p-bob");

        long chatId = createChat(alice, "p-bob");
        assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
        long messageId = send(alice, chatId, "hi");
        JsonNode msg = bob.next();
        assertThat(msg.get("type").asString()).isEqualTo("newMessage");
        assertThat(msg.get("messageId").asLong()).isEqualTo(messageId);
        bob.expectNothing();                               // once, not once per server
    }

    /** Step 9: alice's server does not hold bob's socket, but Redis knows that some server does. */
    @Test
    void lastSeenKnowsUsersOnTheOtherServer() throws Exception {
        TestClient alice = connect(startServer("pubsub"), "s-alice");
        TestClient bob = connect(startServer("pubsub"), "s-bob");
        assertThat(LastSeenTest.ask(alice, "s-bob")).isEqualTo("ONLINE");
        bob.close();
        LastSeenTest.awaitOffline(alice, "s-bob");
        assertThat(LastSeenTest.ask(alice, "s-bob")).as("a time").isNotNull();
    }

    /** Ctrl+C or a deploy, not a crash: the server still has the time to write. */
    @Test
    void stoppingAServerWritesTheTimeOfItsUsers() throws Exception {
        TestClient alice = connect(startServer("pubsub"), "d-alice");
        connect(startServer("pubsub"), "d-bob");
        assertThat(LastSeenTest.ask(alice, "d-bob")).isEqualTo("ONLINE");
        servers.getLast().close();
        LastSeenTest.awaitOffline(alice, "d-bob");
        assertThat(LastSeenTest.ask(alice, "d-bob")).as("a time").isNotNull();
    }

    /** Bob leaves and carol connects while Redis is down, so Redis hears of neither. */
    @Test
    void afterARedisRestartOnlineIsRightAgain() throws Exception {
        TestClient alice = connect(startServer("pubsub"), "q-alice");
        int b = startServer("pubsub");
        TestClient bob = connect(b, "q-bob");
        assertThat(LastSeenTest.ask(alice, "q-bob")).isEqualTo("ONLINE");

        TestClient carol;
        REDIS.getDockerClient().stopContainerCmd(REDIS.getContainerId()).withTimeout(1).exec();
        try {
            bob.close();
            LastSeen onB = servers.getLast().getBean(LastSeen.class);
            ChatServerTest.await(() -> onB.stored("q-bob") != null);
            carol = connect(b, "q-carol");
        } finally {
            REDIS.getDockerClient().startContainerCmd(REDIS.getContainerId()).exec();
        }

        for (int i = 0; i < 100 && !"ONLINE".equals(LastSeenTest.ask(alice, "q-carol")); i++) {
            Thread.sleep(100);
        }
        assertThat(LastSeenTest.ask(alice, "q-carol")).as("carol is here").isEqualTo("ONLINE");
        LastSeenTest.awaitOffline(alice, "q-bob");
        assertThat(LastSeenTest.ask(alice, "q-bob")).as("a time").isNotNull();

        createChat(alice, "q-carol");
        assertThat(carol.next().get("type").asString()).as("pushes work again too").isEqualTo("chatUpdate");
    }

    /** Bob's phone reconnects before the server notices the old socket is gone. */
    @Test
    void closingTheOldSocketKeepsTheNewOneSubscribed() throws Exception {
        int a = startServer("pubsub");
        int b = startServer("pubsub");
        TestClient alice = connect(a, "o-alice");
        TestClient oldBob = connect(b, "o-bob");
        long chatId = createChat(alice, "o-bob");
        oldBob.next();                                     // chatUpdate

        TestClient newBob = connect(b, "o-bob");
        newBob.next();                                     // chatUpdate
        oldBob.close();
        newBob.expectNothing();                            // gives the server time to see the close

        long messageId = send(alice, chatId, "hi");
        assertThat(newBob.next().get("messageId").asLong()).isEqualTo(messageId);
    }

    /** Redis only carries pushes. Without it messages are late, but SUCCESS is still kept. */
    @Test
    void redisDownMeansLateNotLost() throws Exception {
        int a = startServer("pubsub");
        int b = startServer("pubsub");
        TestClient alice = connect(a, "r-alice");
        TestClient bob = connect(b, "r-bob");
        long chatId = createChat(alice, "r-bob");
        bob.next();                                        // chatUpdate

        List<Long> sent = new ArrayList<>();
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            sent.add(send(alice, chatId, "one"));
            sent.add(send(alice, chatId, "two"));          // alice's socket survived the failed publish
            bob = connect(b, "r-bob");                     // connecting works too
            assertThat(bob.next().get("type").asString()).isEqualTo("chatUpdate");
            assertThat(bob.next().get("messageId").asLong()).isEqualTo(sent.get(0));
            assertThat(bob.next().get("messageId").asLong()).isEqualTo(sent.get(1));
        } finally {
            REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }

    int startServer(String route) {
        ConfigurableApplicationContext server = new SpringApplicationBuilder(LabApplication.class).run(
                "--server.port=0",
                "--lab.route=" + route,
                "--lab.pubsub.repair-every=1s",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.data.redis.url=redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        servers.add(server);
        return server.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    }

    /** Waits for "synced": the socket opens a moment before the server knows the client. */
    TestClient connect(int port, String userId) throws InterruptedException {
        return new TestClient(http, port, userId, new JsonMapper()).awaitSynced();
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
}

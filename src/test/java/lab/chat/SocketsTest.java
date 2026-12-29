package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import tools.jackson.databind.json.JsonMapper;

/** The real decorator over a fake network that is stuck. */
class SocketsTest {

    final CountDownLatch writing = new CountDownLatch(1);
    final CountDownLatch unblock = new CountDownLatch(1);
    final WebSocketSession slow = mock(WebSocketSession.class);
    final WebSocketSession bobsSocket = new ConcurrentWebSocketSessionDecorator(slow, 5_000, 10);

    @BeforeEach
    void stuckNetwork() throws Exception {
        when(slow.isOpen()).thenReturn(true);
        when(slow.getAttributes()).thenReturn(Map.of(
                ChatSocketHandler.USER_ID, "bob", ChatSocketHandler.CLIENT_ID, "phone"));
        doAnswer(call -> {
            writing.countDown();
            unblock.await();
            return null;
        }).when(slow).sendMessage(any());
    }

    /**
     * Once its buffer overflows, the decorator silently drops every later message. The socket
     * must be closed, or bob stays "online", gets nothing, and never reconnects to catch up.
     */
    @Test
    void slowClientIsDisconnectedSoItCanCatchUp() throws Exception {
        Sockets sockets = new Sockets();
        sockets.register("bob", "phone", bobsSocket);
        try {
            Thread.ofVirtual().start(() -> sockets.push("bob", "first"));
            assertThat(writing.await(5, TimeUnit.SECONDS)).as("first push is stuck").isTrue();

            assertThat(sockets.push("bob", "more than 10 bytes")).isFalse();

            verify(slow, timeout(5_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
            assertThat(sockets.push("bob", "later")).as("not online any more").isFalse();
            assertThat(sockets.online()).isZero();
        } finally {
            unblock.countDown();
        }
    }

    /** Same trap when a ping, not a message, is what overflows the buffer. */
    @Test
    void failedPingDisconnectsToo() throws Exception {
        // A minute to answer: whoever closes the socket in this test, it is not the pong timeout.
        Heartbeats heartbeats = new Heartbeats(Duration.ofMillis(200), Duration.ofMinutes(1),
                new Sockets(), mock(UserSeqs.class), new JsonMapper());
        try {
            Executors.newVirtualThreadPerTaskExecutor().submit(() -> {
                bobsSocket.sendMessage(new TextMessage("first"));
                return null;
            });
            assertThat(writing.await(5, TimeUnit.SECONDS)).as("first push is stuck").isTrue();
            heartbeats.opened(bobsSocket);

            verify(slow, timeout(5_000).atLeastOnce()).close(any(CloseStatus.class));
        } finally {
            heartbeats.stop();
            unblock.countDown();
        }
    }
}

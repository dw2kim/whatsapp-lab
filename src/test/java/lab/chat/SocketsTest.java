package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** The real decorator over a fake network that is stuck. */
class SocketsTest {

    /**
     * Once its buffer overflows, the decorator silently drops every later message. The socket
     * must be closed, or bob stays "online", gets nothing, and never reconnects to catch up.
     */
    @Test
    void slowClientIsDisconnectedSoItCanCatchUp() throws Exception {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        WebSocketSession slow = mock(WebSocketSession.class);
        when(slow.isOpen()).thenReturn(true);
        doAnswer(call -> {
            writing.countDown();
            unblock.await();
            return null;
        }).when(slow).sendMessage(any());

        Sockets sockets = new Sockets();
        sockets.register("bob", new ConcurrentWebSocketSessionDecorator(slow, 5_000, 10));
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
}

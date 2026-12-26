package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A tiny test client: one WebSocket, collects every JSON message the server sends. It answers
 * pings by itself, like a real client, until goSilent(). Pings and "synced" (step 7) are not
 * collected.
 */
class TestClient implements WebSocket.Listener {

    private final JsonMapper json;
    private final WebSocket ws;
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private final StringBuilder partial = new StringBuilder();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private CompletableFuture<WebSocket> lastSend = CompletableFuture.completedFuture(null);
    private final long readMillis;
    private volatile boolean silent;

    // Step 7. Only the listener thread changes these.
    private volatile boolean syncWhenBehind;
    private volatile int syncs;
    private final CountDownLatch synced = new CountDownLatch(1);
    private boolean syncing;
    private Long base;                                     // "synced": I have everything up to here...
    private long live;                                     // ...plus this many live messages after it

    TestClient(HttpClient http, int port, String userId, JsonMapper json) {
        this(http, port, userId, json, 0);
    }

    /** A slow client: it needs readMillis for every message. */
    TestClient(HttpClient http, int port, String userId, JsonMapper json, long readMillis) {
        this.json = json;
        this.readMillis = readMillis;
        this.ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?userId=" + userId), this)
                .join();
    }

    void send(String text) {
        send(ws, text).join();
    }

    /** One after the other: a WebSocket refuses a second send while one is still going out. */
    private synchronized CompletableFuture<WebSocket> send(WebSocket webSocket, String text) {
        lastSend = lastSend.thenCompose(done -> webSocket.sendText(text, true));
        return lastSend;
    }

    JsonNode next() throws InterruptedException {
        String text = received.poll(5, TimeUnit.SECONDS);
        assertThat(text).as("a message within 5 s").isNotNull();
        return json.readTree(text);
    }

    /** Waits a second and checks that nothing more arrived. */
    void expectNothing() throws InterruptedException {
        assertThat(received.poll(1, TimeUnit.SECONDS)).as("nothing more").isNull();
    }

    /** Like a phone in a tunnel: the socket stays open, but nothing is answered any more. */
    void goSilent() {
        silent = true;
    }

    /** Step 7: compare the number in every ping with our own, and ask for what is missing. */
    void syncWhenBehind() {
        syncWhenBehind = true;
    }

    /** Waits until the server has pushed everything it had for us at connect time. */
    TestClient awaitSynced() throws InterruptedException {
        assertThat(synced.await(5, TimeUnit.SECONDS)).as("synced within 5 s").isTrue();
        return this;
    }

    int syncs() {
        return syncs;
    }

    /** Completes with the close code when the server closes the socket. */
    CompletableFuture<Integer> closed() {
        return closed;
    }

    void close() {
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            if (readMillis > 0) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(readMillis));
            }
            String text = partial.toString();
            partial.setLength(0);
            JsonNode msg = json.readTree(text);
            JsonNode n = msg.get("userSeq");
            Long userSeq = n == null ? null : n.asLong();
            switch (msg.get("type").asString()) {
                case "ping" -> ping(webSocket, userSeq);
                case "synced" -> {
                    base = userSeq;
                    live = 0;
                    syncing = false;
                    synced.countDown();
                }
                default -> {
                    if (userSeq != null && base != null) {
                        if (userSeq > base) {
                            live++;
                        } else {
                            sync(webSocket);               // went backwards: the counter restarted
                        }
                    }
                    received.add(text);
                }
            }
        }
        webSocket.request(1);
        return null;
    }

    private void ping(WebSocket webSocket, Long userSeq) {
        if (silent) {
            return;
        }
        send(webSocket, "{\"type\":\"pong\"}");
        boolean same = userSeq == null || base != null && base + live == userSeq;
        if (!same) {
            sync(webSocket);
        }
    }

    private void sync(WebSocket webSocket) {
        if (syncWhenBehind && !syncing) {
            syncing = true;
            syncs++;
            send(webSocket, "{\"type\":\"sync\"}");
        }
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int code, String reason) {
        closed.complete(code);
        return null;
    }
}

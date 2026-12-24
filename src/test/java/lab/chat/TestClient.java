package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A tiny test client: one WebSocket, collects every JSON message the server sends. */
class TestClient implements WebSocket.Listener {

    private final JsonMapper json;
    private final WebSocket ws;
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private final StringBuilder partial = new StringBuilder();

    TestClient(HttpClient http, int port, String userId, JsonMapper json) {
        this.json = json;
        this.ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws?userId=" + userId), this)
                .join();
    }

    void send(String text) {
        ws.sendText(text, true).join();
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

    void close() {
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            received.add(partial.toString());
            partial.setLength(0);
        }
        webSocket.request(1);
        return null;
    }
}

// A tiny terminal chat client. No install: Java runs this one file directly.
//
//   java client/ChatClient.java alice
//   java client/ChatClient.java alice ws://localhost:8080
//
// Type one JSON command per line and press Enter. Everything the server sends is printed
// with "<-", except pings, which it answers by itself. Ctrl+D (or Ctrl+C) quits.

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

public class ChatClient {

    static CompletableFuture<WebSocket> lastSend = CompletableFuture.completedFuture(null);

    /** One after the other: a WebSocket refuses a second send while one is still going out. */
    static synchronized CompletableFuture<WebSocket> send(WebSocket ws, String text) {
        lastSend = lastSend.thenCompose(done -> ws.sendText(text, true));
        return lastSend;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: java client/ChatClient.java <userId> [ws://localhost:8080]");
            return;
        }
        String userId = args[0];
        String base = args.length > 1 ? args[1] : "ws://localhost:8080";
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create(base + "/ws?userId=" + userId), new WebSocket.Listener() {
                    final StringBuilder partial = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                        partial.append(data);
                        if (last) {
                            String text = partial.toString();
                            partial.setLength(0);
                            if (text.equals("{\"type\":\"ping\"}")) {
                                send(w, "{\"type\":\"pong\"}");      // step 6: "still here"
                            } else {
                                System.out.println("<- " + text);
                            }
                        }
                        w.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                        System.out.println("closed by server: " + code + " " + reason);
                        System.exit(0);
                        return null;
                    }

                    @Override
                    public void onError(WebSocket w, Throwable error) {
                        System.out.println("error: " + error);
                        System.exit(1);
                    }
                }).join();

        System.out.println("connected as " + userId + ". Type a JSON command and press Enter.");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null) {
            if (!line.isBlank()) {
                send(ws, line).join();
            }
        }
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }
}

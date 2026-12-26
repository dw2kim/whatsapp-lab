// A tiny terminal chat client. No install: Java runs this one file directly.
//
//   java client/ChatClient.java alice
//   java client/ChatClient.java alice/phone          one of her devices (step 8); default: main
//   java client/ChatClient.java alice ws://localhost:8080
//
// Type one JSON command per line and press Enter. Everything the server sends is printed
// with "<-", except pings, which it answers by itself. If a ping says we missed messages, it asks
// for them (step 7). Ctrl+D (or Ctrl+C) quits.

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ChatClient {

    static CompletableFuture<WebSocket> lastSend = CompletableFuture.completedFuture(null);

    /** One after the other: a WebSocket refuses a second send while one is still going out. */
    static synchronized CompletableFuture<WebSocket> send(WebSocket ws, String text) {
        lastSend = lastSend.thenCompose(done -> ws.sendText(text, true));
        return lastSend;
    }

    // Step 7: "synced" says we have everything up to base; live = messages pushed after that.
    // Only the listener below uses these.
    static final Pattern USER_SEQ = Pattern.compile("\"userSeq\":(\\d+)}$");
    static long base = -1;                                 // -1 = not synced yet
    static long live = 0;
    static boolean syncing = false;

    static final Pattern SENT = Pattern.compile("^\\{\"type\":\"(?:sendMessage|createChat)\",\"status\":\"SUCCESS\",\"((?:messageId|chatId)\":\\d+)");
    static final Pattern ECHO = Pattern.compile("^\\{\"type\":\"(?:newMessage\",\"chatId\":\\d+|chatUpdate\"),\"((?:messageId|chatId)\":\\d+)");
    static final Set<String> mine = new HashSet<>();

    static void received(WebSocket ws, String text) {
        Matcher m = USER_SEQ.matcher(text);
        long userSeq = m.find() ? Long.parseLong(m.group(1)) : -1;     // -1 = no number
        if (text.startsWith("{\"type\":\"ping\"")) {
            send(ws, "{\"type\":\"pong\"}");               // step 6: "still here"
            if (userSeq >= 0 && userSeq != base + live) {
                sync(ws, "I have " + Math.max(0, base + live) + ", the ping says " + userSeq);
            }
            return;
        }
        if (text.startsWith("{\"type\":\"synced\"")) {
            base = userSeq;
            live = 0;
            syncing = false;
        } else if (userSeq > base && base >= 0) {
            live++;
        } else if (userSeq >= 0 && base >= 0) {
            sync(ws, "I had " + base + " and now get number " + userSeq);   // the counter restarted
        }
        // Step 8: what we send or create comes back, because our other devices need it. Hide it.
        Matcher sent = SENT.matcher(text);
        Matcher echo = ECHO.matcher(text);
        if (sent.find()) {
            mine.add(sent.group(1));
        } else if (echo.find() && mine.remove(echo.group(1))) {
            return;
        }
        System.out.println("<- " + text);
    }

    static void sync(WebSocket ws, String why) {
        if (!syncing) {
            System.out.println("-- " + why + ": asking for my inbox");
            syncing = true;
            send(ws, "{\"type\":\"sync\"}");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: java client/ChatClient.java <userId>[/<clientId>] [ws://localhost:8080]");
            return;
        }
        String userId = args[0];
        String base = args.length > 1 ? args[1] : "ws://localhost:8080";
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create(base + "/ws?userId=" + userId.replace("/", "&clientId=")), new WebSocket.Listener() {
                    final StringBuilder partial = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                        partial.append(data);
                        if (last) {
                            String text = partial.toString();
                            partial.setLength(0);
                            received(w, text);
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

package lab.chat;

import org.springframework.web.socket.WebSocketSession;

/**
 * Step 5: how a push finds the server that holds the user's socket
 * (docs/design/05-deep-dives.md section 3). Set with ROUTE=local|pubsub.
 */
interface Router {

    /** The user connected to this server. When this returns, pushes to them arrive here. */
    void register(String userId, WebSocketSession session);

    /** This socket closed. */
    void unregister(String userId, WebSocketSession session);

    /** Best effort. Returns false if, as far as we can tell, nobody got it. */
    boolean push(String userId, String json);
}

package lab.chat;

import org.springframework.web.socket.WebSocketSession;

/**
 * Step 5: how a push finds the server that holds the user's socket
 * (docs/design/05-deep-dives.md section 3). Set with ROUTE=local|pubsub.
 */
interface Router {

    /** This client of the user connected to this server. When this returns, pushes to them arrive here. */
    void register(String userId, String clientId, WebSocketSession session);

    /** This socket closed. */
    void unregister(String userId, String clientId, WebSocketSession session);

    /** To every client of the user, on any server. Best effort. Returns false if, as far as we can tell, nobody got it. */
    boolean push(String userId, String json);

    /** Step 9: does any client of the user have a connection, on any server, as far as we can tell? */
    boolean isOnline(String userId);
}

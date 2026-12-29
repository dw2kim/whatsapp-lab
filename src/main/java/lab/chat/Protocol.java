package lab.chat;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The JSON commands on the WebSocket (docs/design/03-api.md). Every command has a "type".
 * Replies to the client's own command carry the same type plus a "status".
 */
final class Protocol {

    private Protocol() {
    }

    /** Client -> server. One shape for all commands; each type uses some of the fields. */
    record Command(String type, List<String> participants, String name, Long chatId, String body,
            Long messageId, Long afterSeq, String clientId, String targetUserId) {
    }

    // Server -> client: replies.

    record ChatCreated(String type, String status, long chatId) {
        ChatCreated(long chatId) {
            this("createChat", "SUCCESS", chatId);
        }
    }

    record MessageStored(String type, String status, long messageId) {
        MessageStored(long messageId) {
            this("sendMessage", "SUCCESS", messageId);
        }
    }

    record ClientRemoved(String type, String status) {
        ClientRemoved() {
            this("removeClient", "SUCCESS");
        }
    }

    /** Step 9. lastSeen is "ONLINE", a time, or null: never seen. */
    record LastSeenIs(String type, String status, String targetUserId, String lastSeen) {
        LastSeenIs(String targetUserId, String lastSeen) {
            this("getLastSeen", "SUCCESS", targetUserId, lastSeen);
        }
    }

    record Failed(String type, String status, String reason) {
        Failed(String type, String reason) {
            this(type, "FAILURE", reason);
        }
    }

    // Server -> client: pushes.

    /**
     * seq = number in the chat, only with DELIVERY=cursor (step 4). userSeq = number among all the
     * recipient's messages, only on a live push (step 7). Left out of the JSON when null.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record NewMessage(String type, long chatId, long messageId, String senderId, String body,
            OffsetDateTime createdAt, Long seq, Long userSeq) {
        NewMessage(ChatStore.StoredMessage m, Long userSeq) {
            this("newMessage", m.chatId(), m.messageId(), m.senderId(), m.body(), m.createdAt(), m.seq(), userSeq);
        }

        NewMessage(ChatStore.StoredMessage m) {
            this(m, null);
        }
    }

    /** Step 7: "answer me, and by the way, your messages are numbered up to userSeq". */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Ping(String type, Long userSeq) {
        Ping(Long userSeq) {
            this("ping", userSeq);
        }
    }

    /** Step 7: the inbox was just pushed. You have everything up to userSeq. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Synced(String type, Long userSeq) {
        Synced(Long userSeq) {
            this("synced", userSeq);
        }
    }

    record ChatUpdate(String type, long chatId, String name, List<String> participants) {
        ChatUpdate(ChatStore.NewChat c) {
            this("chatUpdate", c.chatId(), c.name(), c.participants());
        }
    }
}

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
            Long messageId, Long afterSeq) {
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

    record Failed(String type, String status, String reason) {
        Failed(String type, String reason) {
            this(type, "FAILURE", reason);
        }
    }

    // Server -> client: pushes.

    /** seq is left out of the JSON unless DELIVERY=cursor. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record NewMessage(String type, long chatId, long messageId, String senderId, String body,
            OffsetDateTime createdAt, Long seq) {
        NewMessage(ChatStore.StoredMessage m) {
            this("newMessage", m.chatId(), m.messageId(), m.senderId(), m.body(), m.createdAt(), m.seq());
        }
    }

    record ChatUpdate(String type, long chatId, String name, List<String> participants) {
        ChatUpdate(ChatStore.NewChat c) {
            this("chatUpdate", c.chatId(), c.name(), c.participants());
        }
    }
}

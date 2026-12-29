package lab.chat;

import java.time.OffsetDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * Step 9: "last seen today at 9:41" (docs/design/05-deep-dives.md section 7). While a user is
 * connected we need no time at all: the open connection says ONLINE. So the time is written once, when
 * a connection closes, and not on every heartbeat. Set with LAST_SEEN=disconnect|heartbeat.
 */
@Component
class LastSeen {

    private static final Logger log = LoggerFactory.getLogger(LastSeen.class);

    enum WriteOn { DISCONNECT, HEARTBEAT }

    private final JdbcClient db;
    private final Router router;
    private final Sockets sockets;
    private final WriteOn writeOn;
    private volatile boolean stopped;

    LastSeen(JdbcClient db, Router router, Sockets sockets, @Value("${lab.last-seen}") String writeOn) {
        this.db = db;
        this.router = router;
        this.sockets = sockets;
        this.writeOn = WriteOn.valueOf(writeOn.trim().toUpperCase());
    }

    /** A pong or any other command. The break: one write per user every 10 s, for ever. */
    void heardFrom(String userId) {
        if (writeOn == WriteOn.HEARTBEAT) {
            tryToWrite(userId);
        }
    }

    void disconnected(String userId) {
        if (writeOn == WriteOn.DISCONNECT && !stopped) {
            tryToWrite(userId);
        }
    }

    /**
     * Ctrl+C or a deploy. The sockets are closed after the database pool, too late for disconnected().
     * So write for everyone now: Spring stops us before the pool, because we use it.
     */
    @PreDestroy
    void stop() {
        if (writeOn == WriteOn.DISCONNECT) {
            try {
                for (String userId : sockets.users()) {
                    write(userId, OffsetDateTime.now());
                }
            } catch (RuntimeException e) {                 // no database: do not wait for it once per user
                log.warn("stopping, last seen not written for everyone: {}", e.toString());
            }
        }
        stopped = true;
    }

    /** "ONLINE", or the last time they were, or null: never. */
    String of(String userId) {
        // Online first, the table second. A disconnect writes the time before it says "offline"
        // (ChatSocketHandler), so whoever is not online any more has their time in the table.
        if (router.isOnline(userId)) {
            return "ONLINE";
        }
        OffsetDateTime time = stored(userId);
        return time == null ? null : time.toString();
    }

    OffsetDateTime stored(String userId) {
        return db.sql("select last_seen from last_seen where user_id = ?")
                .param(userId)
                .query(OffsetDateTime.class)
                .optional()
                .orElse(null);
    }

    /** Only forward: two servers may report bob at the same moment, and the older time may come last. */
    void write(String userId, OffsetDateTime time) {
        db.sql("""
                insert into last_seen (user_id, last_seen) values (?, ?)
                on conflict (user_id) do update set last_seen = excluded.last_seen
                where last_seen.last_seen < excluded.last_seen""")
                .params(userId, time)
                .update();
    }

    /** Nice to have: if it fails, the connection must still be cleaned up, or stay open. */
    private void tryToWrite(String userId) {
        try {
            write(userId, OffsetDateTime.now());
        } catch (RuntimeException e) {
            log.warn("last seen of {} not written: {}", userId, e.toString());
        }
    }
}

package lab.chat;

import java.time.OffsetDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.annotation.PreDestroy;

/**
 * Not a lab step: with DEMO=true, everything older than a day is deleted, also what was never delivered.
 * So the lab's promise (30 days) does not hold in the public demo.
 */
@Component
@ConditionalOnProperty(name = "lab.demo", havingValue = "true")
class DemoCleanup {

    private static final Logger log = LoggerFactory.getLogger(DemoCleanup.class);

    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final DemoLimits limits;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    DemoCleanup(JdbcClient db, TransactionTemplate transaction, DemoLimits limits) {
        this.db = db;
        this.transaction = transaction;
        this.limits = limits;
        // Without it Postgres reads all of inbox_entry for every message it deletes. Not a Flyway file:
        // only the demo deletes messages, and the lab's writes should not pay for it.
        db.sql("create index if not exists demo_inbox_entry_message on inbox_entry (message_id)").update();
        timer.scheduleWithFixedDelay(this::cleanUp, 1, 60, TimeUnit.MINUTES);
    }

    private void cleanUp() {
        try {
            deleteOlderThan(OffsetDateTime.now().minusDays(1));
            limits.recount();
        } catch (RuntimeException e) {                     // e.g. somebody just wrote to an old chat
            log.warn("cleanup failed, next try in an hour: {}", e.toString());
        }
    }

    void deleteOlderThan(OffsetDateTime cutoff) {
        transaction.executeWithoutResult(status -> {
            // A new message in an old chat waits until we are done. Otherwise it could arrive halfway:
            // the participants are gone already, but the chat stays.
            db.sql("select id from chat where created_at < ? for update").param(cutoff).query(Long.class).list();
            delete("""
                    delete from inbox_entry where message_id in (
                      select id from message where created_at < ?)""", cutoff);
            delete("delete from message where created_at < ?", cutoff);
            // An old chat stays as long as somebody writes in it.
            delete("""
                    delete from chat_participant where chat_id in (
                      select id from chat c where created_at < ?
                      and not exists (select 1 from message m where m.chat_id = c.id))""", cutoff);
            int chats = delete("""
                    delete from chat c where created_at < ?
                    and not exists (select 1 from message m where m.chat_id = c.id)""", cutoff);
            delete("""
                    delete from client c where created_at < ?
                    and not exists (select 1 from chat_participant p where p.user_id = c.user_id)""", cutoff);
            delete("delete from last_seen where last_seen < ?", cutoff);
            log.info("cleanup: {} old chats deleted", chats);
        });
    }

    private int delete(String sql, OffsetDateTime cutoff) {
        return db.sql(sql).param(cutoff).update();
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}

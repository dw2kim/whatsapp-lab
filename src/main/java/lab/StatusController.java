package lab;

import java.time.OffsetDateTime;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Template only: proves the app, Postgres and plain SQL are wired. Delete it in step 2,
 * when the topic's first real endpoint exists.
 */
@RestController
class StatusController {

    private final JdbcClient db;

    StatusController(JdbcClient db) {
        this.db = db;
    }

    @GetMapping("/status")
    Map<String, Object> status() {
        OffsetDateTime dbTime = db.sql("SELECT now()").query(OffsetDateTime.class).single();
        return Map.of("app", "up", "dbTime", dbTime);
    }
}

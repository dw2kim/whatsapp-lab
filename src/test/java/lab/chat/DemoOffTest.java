package lab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import lab.TestcontainersConfig;
import tools.jackson.databind.json.JsonMapper;

/** The default: the lab steps and load tests see no limits. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class DemoOffTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Autowired
    JdbcClient db;

    @Autowired
    ObjectProvider<DemoLimits> limits;

    @Autowired
    ObjectProvider<DemoCleanup> cleanup;

    @Test
    void noLimits() throws Exception {
        assertThat(limits.getIfAvailable()).isNull();
        assertThat(cleanup.getIfAvailable()).isNull();
        assertThat(db.sql("select count(*) from pg_indexes where indexname like 'demo%'").query(Long.class).single())
                .as("the load tests write as fast as before").isZero();
        TestClient ana = new TestClient(HttpClient.newHttpClient(), port, "x".repeat(41), json).awaitSynced();
        long chatId = DemoTest.createChat(ana, "o1-bob");
        for (int i = 0; i < 31; i++) {
            assertThat(DemoTest.send(ana, chatId, "x".repeat(501)).get("status").asString()).isEqualTo("SUCCESS");
        }
    }
}

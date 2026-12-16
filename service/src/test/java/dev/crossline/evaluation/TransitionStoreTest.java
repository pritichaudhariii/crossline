package dev.crossline.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.crossline.ApiClient;
import dev.crossline.IntegrationTest;
import dev.crossline.engine.Trade;
import dev.crossline.engine.Transition;
import dev.crossline.engine.Transition.Kind;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

class TransitionStoreTest extends IntegrationTest {
    @LocalServerPort int port;
    @Autowired DataSource database;
    @Autowired JdbcTemplate jdbc;
    TransitionStore store;
    long alertId;

    @BeforeEach
    void createAlert() throws Exception {
        store = new TransitionStore(database);
        ApiClient user = ApiClient.register(port);
        user.put("/api/me/phone", "{\"phone\":\"+14155550100\"}");
        // A symbol that never trades here, so only this test changes the alert.
        alertId = user.post("/api/alerts", """
                {"symbol":"STORE","direction":"ABOVE","price":100,"notifyEmail":true}""").body().get("id").asLong();
    }

    private Transition transition(Kind kind, int firing, long price) {
        return new Transition(kind, alertId, firing, price, new Trade("STORE", price, 1_765_000_000_123_456_789L, 0), 0);
    }

    private Map<String, Object> alert() {
        return jdbc.queryForMap("select armed, firings, last_fired_at from alert where id = ?", alertId);
    }

    @Test
    void savingABatchAgainChangesNothing() throws Exception {
        List<Transition> batch = List.of(
                transition(Kind.FIRED, 1, 1_000_000), transition(Kind.REARMED, 1, 990_000), transition(Kind.FIRED, 2, 1_000_100));
        store.save(batch);
        Map<String, Object> after = alert();
        store.save(batch);
        assertThat(alert()).isEqualTo(after).containsEntry("armed", false).containsEntry("firings", 2);
        assertThat(jdbc.queryForList("select event_id from outbox where payload->>'alertId' = ? order by id", String.class,
                Long.toString(alertId))).containsExactly(alertId + "-1", alertId + "-2");
    }

    @Test
    void contactDetailsAreOnlyThereForTheChosenChannels() throws Exception {
        store.save(List.of(transition(Kind.FIRED, 1, 1_000_000)));
        Map<String, Object> row = jdbc.queryForMap("""
                select payload->>'email' as email, payload->>'phone' as phone, channels::text as channels,
                       payload->>'price' as price, (payload->>'tradedAt')::timestamptz = '2025-12-06T05:46:40.123456Z' as exact
                  from outbox where event_id = ?""", alertId + "-1");
        assertThat(row.get("email")).asString().endsWith("@example.com");
        assertThat(row).containsEntry("phone", null).containsEntry("channels", "{email}")
                .containsEntry("price", "100.0000").containsEntry("exact", true);
    }

    @Test
    void aFiringOfADeletedAlertIsDropped() throws Exception {
        jdbc.update("delete from alert where id = ?", alertId);
        store.save(List.of(transition(Kind.FIRED, 1, 1_000_000)));
        assertThat(jdbc.queryForObject("select count(*) from outbox where event_id = ?", Integer.class, alertId + "-1")).isZero();
    }
}

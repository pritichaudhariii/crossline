package dev.crossline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.crossline.engine.Trade;
import dev.crossline.feed.TradeSink;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/** From a trade on the feed to the browser and the history, through the real queues. */
class AlertPipelineTest extends IntegrationTest {
    @LocalServerPort int port;
    @Autowired TradeSink sink;
    @Autowired JdbcTemplate jdbc;
    ApiClient user;

    @BeforeEach
    void register() throws Exception {
        user = ApiClient.register(port);
    }

    private void trade(String symbol, double price) throws Exception {
        sink.accept(new Trade(symbol, Math.round(price * 10_000), System.currentTimeMillis() * 1_000_000, System.nanoTime()));
    }

    private long alertAbove(String symbol, double price) throws Exception {
        var reply = user.post("/api/alerts",
                "{\"symbol\":\"%s\",\"direction\":\"ABOVE\",\"price\":%s,\"rearmPercent\":1}".formatted(symbol, price));
        assertThat(reply.status()).isEqualTo(201);
        return reply.body().get("id").asLong();
    }

    private StompSession connect(ApiClient client, List<Map<String, Object>> received) throws Exception {
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new JacksonJsonMessageConverter());
        StompHeaders headers = new StompHeaders();
        if (client != null) headers.add("Authorization", "Bearer " + client.token);
        StompSession session = stomp.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
                new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
        session.subscribe("/user/queue/alerts", new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders h) { return Map.class; }
            @SuppressWarnings("unchecked")
            @Override public void handleFrame(StompHeaders h, Object payload) { received.add((Map<String, Object>) payload); }
        });
        Thread.sleep(300); // the simple broker does not acknowledge subscriptions
        return session;
    }

    @Test
    void aFiredAlertReachesItsOwnerAndTheHistoryOnce() throws Exception {
        List<Map<String, Object>> mine = new CopyOnWriteArrayList<>();
        List<Map<String, Object>> theirs = new CopyOnWriteArrayList<>();
        ApiClient other = ApiClient.register(port);
        StompSession a = connect(user, mine);
        StompSession b = connect(other, theirs);

        long id = alertAbove("PIPE", 100);
        for (double price : new double[] {99, 100.5, 99.8, 100.2, 99.9, 101}) trade("PIPE", price); // hovers: one firing
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(mine).hasSize(1);
            assertThat(user.get("/api/alerts/history").body()).hasSize(1);
        });
        assertThat(mine.getFirst()).containsEntry("eventId", id + "-1").containsEntry("symbol", "PIPE")
                .doesNotContainKeys("email", "phone");

        trade("PIPE", 98.9); // past the 1% band
        trade("PIPE", 100);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(mine).hasSize(2);
            assertThat(user.get("/api/alerts/history").body()).hasSize(2);
        });
        var alert = user.get("/api/alerts").body().get(0);
        assertThat(alert.get("armed").asBoolean()).isFalse();
        assertThat(alert.get("firings").asInt()).isEqualTo(2);
        assertThat(theirs).isEmpty();
        a.disconnect();
        b.disconnect();
    }

    @Test
    void aDeletedAlertStaysQuiet() throws Exception {
        long id = alertAbove("GONE", 100);
        long kept = alertAbove("GONE", 100);
        user.delete("/api/alerts/" + id);
        trade("GONE", 101);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(user.get("/api/alerts/history").body()).hasSize(1));
        assertThat(user.get("/api/alerts/history").body().get(0).get("alertId").asLong()).isEqualTo(kept);
    }

    @Test
    void aRowLeftInTheOutboxByACrashIsPublishedAndACopyIsIgnored() throws Exception {
        long userId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, user.email);
        String payload = """
                {"eventId":"crash-%1$d","userId":%1$d,"alertId":1,"symbol":"CRSH","direction":"ABOVE",
                 "threshold":10,"price":10.5,"tradedAt":"2026-12-15T15:00:00+00:00"}""".formatted(userId);
        jdbc.update("insert into outbox (event_id, payload, channels) values (?, ?::jsonb, '{}')", "crash-" + userId, payload);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(user.get("/api/alerts/history").body()).hasSize(1));

        // A crash after publishing and before marking the row makes the publisher send it again.
        jdbc.update("update outbox set published_at = null where event_id = ?", "crash-" + userId);
        await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                "select published_at is not null from outbox where event_id = ?", Boolean.class, "crash-" + userId));
        String queue = SQS.getQueueUrl(b -> b.queueName("crossline-history")).queueUrl();
        await().atMost(Duration.ofSeconds(20)).until(() -> SQS.getQueueAttributes(b -> b.queueUrl(queue).attributeNamesWithStrings("All"))
                .attributesAsStrings().entrySet().stream()
                .filter(e -> e.getKey().startsWith("ApproximateNumberOfMessages")).allMatch(e -> e.getValue().equals("0")));
        assertThat(user.get("/api/alerts/history").body()).hasSize(1);
    }

    @Test
    void theWebSocketNeedsAToken() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> connect(null, new CopyOnWriteArrayList<>())))
                .isInstanceOf(ExecutionException.class);
    }
}

package dev.crossline.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchRequest;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;
import tools.jackson.databind.json.JsonMapper;

/** The publisher against a database of its own and an SNS that misbehaves. */
class OutboxPublisherTest {
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static HikariDataSource database;
    private static JdbcTemplate jdbc;

    private final Map<String, AtomicInteger> accepted = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger mostAtOnce = new AtomicInteger();

    @BeforeAll
    static void start() {
        POSTGRES.start();
        database = new HikariDataSource();
        database.setJdbcUrl(POSTGRES.getJdbcUrl());
        database.setUsername(POSTGRES.getUsername());
        database.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(database).load().migrate();
        jdbc = new JdbcTemplate(database);
    }

    @AfterAll
    static void stop() {
        database.close();
        POSTGRES.stop();
    }

    /** In the first round one request fails as a whole, and another has a message refused. */
    private final SnsClient flaky = new SnsClient() {
        @Override public String serviceName() { return "sns"; }
        @Override public void close() {}

        @Override
        public PublishBatchResponse publishBatch(PublishBatchRequest request) {
            int call = calls.incrementAndGet();
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                Thread.sleep(50);
                if (call == 3) throw new IllegalStateException("connection reset");
                List<PublishBatchRequestEntry> entries = request.publishBatchRequestEntries();
                boolean refuse = call == 5;
                for (PublishBatchRequestEntry entry : entries.subList(refuse ? 1 : 0, entries.size())) {
                    String id = JsonMapper.shared().readTree(entry.message()).get("eventId").asString();
                    accepted.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
                }
                PublishBatchResponse.Builder response = PublishBatchResponse.builder();
                if (refuse) {
                    response.failed(BatchResultErrorEntry.builder()
                            .id(entries.getFirst().id()).code("Throttled").message("slow down").build());
                }
                return response.build();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                running.decrementAndGet();
            }
        }
    };

    @Test
    void sendsInParallelAndRepeatsOnlyWhatFailed() {
        jdbc.update("""
                insert into outbox (event_id, user_id, alert_id, symbol, direction, threshold, price, traded_at)
                select i || '-1', 1, i, 'AAPL', 'ABOVE', 1000000, 1000100, now() from generate_series(1, 505) i""");
        OutboxPublisher publisher = new OutboxPublisher(jdbc, flaky, JsonMapper.shared(), "topic", 8, true);
        publisher.start();
        try {
            await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject(
                    "select count(*) from outbox where published_at is null", Integer.class) == 0);
        } finally {
            publisher.stop();
        }
        assertThat(accepted).hasSize(505);
        assertThat(accepted.values()).allMatch(times -> times.get() == 1);
        assertThat(mostAtOnce.get()).isBetween(2, 8);
    }
}

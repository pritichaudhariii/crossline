package dev.crossline.messaging;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Price;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import tools.jackson.databind.json.JsonMapper;

/** The two queues this service reads. The third one, for email and SMS, belongs to the Lambda. */
@Component
class Consumers implements SmartLifecycle {
    private final List<QueueConsumer> consumers;
    private final boolean enabled;
    private final JdbcTemplate jdbc;
    private final SimpMessagingTemplate browsers;
    private volatile boolean running;

    Consumers(SqsClient sqs, JsonMapper json, CrosslineProperties properties, JdbcTemplate jdbc, SimpMessagingTemplate browsers) {
        this.jdbc = jdbc;
        this.browsers = browsers;
        this.enabled = properties.messaging().enabled();
        this.consumers = List.of(
                new QueueConsumer(sqs, json, properties.messaging().pushQueue(), this::push),
                new QueueConsumer(sqs, json, properties.messaging().historyQueue(), this::record));
    }

    /** Reaches the user's open tabs. Nobody connected is fine: the app reads the history when it opens. */
    private void push(AlertEvent event) {
        browsers.convertAndSendToUser(Long.toString(event.userId()), "/queue/alerts", event.withoutContact());
    }

    /** SQS can deliver a message twice; the event id is the primary key, so the copy changes nothing. */
    private void record(AlertEvent e) {
        jdbc.update("""
                insert into alert_history (event_id, user_id, alert_id, symbol, direction, threshold, price, traded_at)
                select ?, id, ?, ?, ?, ?, ?, ? from app_user where id = ?
                on conflict (event_id) do nothing
                """,
                e.eventId(), e.alertId(), e.symbol(), e.direction(), Price.fromDecimal(e.threshold()),
                Price.fromDecimal(e.price()), e.tradedAt().atOffset(ZoneOffset.UTC), e.userId());
    }

    @Override
    public void start() {
        if (enabled) consumers.forEach(QueueConsumer::start);
        running = true;
    }

    @Override
    public void stop() {
        consumers.forEach(QueueConsumer::stop);
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}

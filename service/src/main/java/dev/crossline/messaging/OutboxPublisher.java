package dev.crossline.messaging;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Price;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes outbox rows to SNS and marks them as published. A crash between the two publishes a row
 * twice; it keeps its event id, so the consumers recognise the copy.
 *
 * <p>SNS takes ten messages per request. One thread reads the outbox and sends several requests at the
 * same time, because in a burst the waiting for each answer adds up to far more than the work.
 */
@Component
public class OutboxPublisher implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int SNS_BATCH = 10;

    private final JdbcTemplate jdbc;
    private final SnsClient sns;
    private final JsonMapper json;
    private final String topicArn;
    private final int parallelRequests;
    private final boolean enabled;
    private final Semaphore work = new Semaphore(0);
    private volatile Thread thread;

    @Autowired
    OutboxPublisher(JdbcTemplate jdbc, SnsClient sns, JsonMapper json, CrosslineProperties properties) {
        this(jdbc, sns, json, properties.messaging().topicArn(), properties.messaging().parallelRequests(),
                properties.messaging().enabled());
    }

    public OutboxPublisher(JdbcTemplate jdbc, SnsClient sns, JsonMapper json, String topicArn, int parallelRequests, boolean enabled) {
        this.jdbc = jdbc;
        this.sns = sns;
        this.json = json;
        this.topicArn = topicArn;
        this.parallelRequests = parallelRequests;
        this.enabled = enabled;
    }

    /** Called after new rows have been committed. */
    public void wakeUp() {
        if (work.availablePermits() == 0) work.release();
    }

    private void run() {
        long pause = 1;
        try (ExecutorService requests = Executors.newVirtualThreadPerTaskExecutor()) {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    // The timeout picks up rows left by an earlier run or a failed publish.
                    work.tryAcquire(1, TimeUnit.SECONDS);
                    while (publishNext(requests)) { }
                    pause = 1;
                } catch (RuntimeException e) {
                    if (Thread.currentThread().isInterrupted()) return;
                    log.error("Cannot publish fired alerts, trying again in {} s", pause, e);
                    TimeUnit.SECONDS.sleep(pause);
                    pause = Math.min(pause * 2, 30);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return true if there may be more to publish */
    private boolean publishNext(ExecutorService requests) throws InterruptedException {
        int limit = SNS_BATCH * parallelRequests;
        List<AlertEvent> events = jdbc.query("""
                select event_id, user_id, alert_id, symbol, direction, threshold, price, traded_at, email, phone
                  from outbox where published_at is null order by position limit ?
                """, OutboxPublisher::event, limit);
        if (events.isEmpty()) return false;

        List<Future<List<String>>> answers = new ArrayList<>();
        for (int from = 0; from < events.size(); from += SNS_BATCH) {
            List<AlertEvent> batch = events.subList(from, Math.min(from + SNS_BATCH, events.size()));
            answers.add(requests.submit(() -> publish(batch)));
        }
        // Mark what went out even if other requests failed, so only the failed ones are sent again.
        List<String> published = new ArrayList<>();
        Throwable failure = null;
        for (Future<List<String>> answer : answers) {
            try {
                published.addAll(answer.get());
            } catch (ExecutionException e) {
                failure = e.getCause();
            }
        }
        jdbc.update("update outbox set published_at = now() where event_id = any(?)", (Object) published.toArray(String[]::new));
        if (published.size() < events.size()) {
            throw new IllegalStateException(events.size() - published.size() + " events were not published", failure);
        }
        return events.size() == limit;
    }

    /** @return the ids of the events SNS accepted */
    private List<String> publish(List<AlertEvent> batch) {
        List<PublishBatchRequestEntry> entries = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            AlertEvent event = batch.get(i);
            entries.add(PublishBatchRequestEntry.builder()
                    .id(Integer.toString(i)).message(json.writeValueAsString(event)).messageAttributes(channels(event)).build());
        }
        PublishBatchResponse response = sns.publishBatch(b -> b.topicArn(topicArn).publishBatchRequestEntries(entries));

        Set<String> refused = new HashSet<>();
        for (BatchResultErrorEntry error : response.failed()) {
            refused.add(error.id());
            log.warn("SNS refused event {}: {} {}", batch.get(Integer.parseInt(error.id())).eventId(), error.code(), error.message());
        }
        List<String> accepted = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            if (!refused.contains(Integer.toString(i))) accepted.add(batch.get(i).eventId());
        }
        return accepted;
    }

    /** The notify queue's subscription filters on this, so the Lambda only runs when there is something to send. */
    private static Map<String, MessageAttributeValue> channels(AlertEvent event) {
        List<String> channels = new ArrayList<>();
        if (event.email() != null) channels.add("\"email\"");
        if (event.phone() != null) channels.add("\"sms\"");
        if (channels.isEmpty()) return Map.of();
        return Map.of("channels", MessageAttributeValue.builder().dataType("String.Array").stringValue(channels.toString()).build());
    }

    private static AlertEvent event(ResultSet r, int row) throws SQLException {
        return new AlertEvent(r.getString("event_id"), r.getLong("user_id"), r.getLong("alert_id"), r.getString("symbol"),
                r.getString("direction"), Price.toDecimal(r.getLong("threshold")), Price.toDecimal(r.getLong("price")),
                r.getObject("traded_at", OffsetDateTime.class).toInstant(), r.getString("email"), r.getString("phone"));
    }

    @Scheduled(cron = "0 15 4 * * *")
    void deleteOld() {
        int deleted = jdbc.update("delete from outbox where published_at < now() - interval '7 days'");
        log.info("Deleted {} published outbox rows", deleted);
    }

    @Override
    public void start() {
        if (enabled) thread = Thread.ofVirtual().name("outbox-publisher").start(this::run);
    }

    @Override
    public void stop() {
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }

    @Override
    public int getPhase() {
        return -1; // stops after the evaluation service
    }
}

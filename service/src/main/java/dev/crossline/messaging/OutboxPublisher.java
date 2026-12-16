package dev.crossline.messaging;

import dev.crossline.CrosslineProperties;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.BatchResultErrorEntry;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;

/**
 * Publishes outbox rows to SNS and marks them as published. A crash between the two publishes a row
 * twice; it keeps its event id, so the consumers recognise the copy.
 */
@Component
public class OutboxPublisher implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int SNS_BATCH = 10;

    private final JdbcTemplate jdbc;
    private final SnsClient sns;
    private final CrosslineProperties.Messaging settings;
    private final Semaphore work = new Semaphore(0);
    private volatile Thread thread;

    OutboxPublisher(JdbcTemplate jdbc, SnsClient sns, CrosslineProperties properties) {
        this.jdbc = jdbc;
        this.sns = sns;
        this.settings = properties.messaging();
    }

    private record Row(long id, String eventId, String payload, List<String> channels) {}

    /** Called after new rows have been committed. */
    public void wakeUp() {
        if (work.availablePermits() == 0) work.release();
    }

    private void run() {
        long pause = 1;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                // The timeout picks up rows left by an earlier run or a failed publish.
                work.tryAcquire(1, TimeUnit.SECONDS);
                while (publishNext() == SNS_BATCH) { }
                pause = 1;
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) return;
                log.error("Cannot publish fired alerts, trying again in {} s", pause, e);
                try {
                    TimeUnit.SECONDS.sleep(pause);
                } catch (InterruptedException stopped) {
                    return;
                }
                pause = Math.min(pause * 2, 30);
            }
        }
    }

    private int publishNext() {
        List<Row> rows = jdbc.query(
                "select id, event_id, payload::text, channels from outbox where published_at is null order by id limit " + SNS_BATCH,
                (r, n) -> new Row(r.getLong(1), r.getString(2), r.getString(3), List.of((String[]) r.getArray(4).getArray())));
        if (rows.isEmpty()) return 0;

        List<PublishBatchRequestEntry> entries = new ArrayList<>();
        for (Row row : rows) {
            Map<String, MessageAttributeValue> attributes = new HashMap<>();
            if (!row.channels().isEmpty()) {
                // The notify queue's subscription filters on this, so the Lambda only runs when there is something to send.
                attributes.put("channels", MessageAttributeValue.builder().dataType("String.Array")
                        .stringValue(row.channels().stream().collect(Collectors.joining("\",\"", "[\"", "\"]"))).build());
            }
            entries.add(PublishBatchRequestEntry.builder()
                    .id(Long.toString(row.id())).message(row.payload()).messageAttributes(attributes).build());
        }
        PublishBatchResponse response = sns.publishBatch(b -> b.topicArn(settings.topicArn()).publishBatchRequestEntries(entries));

        Set<String> failed = new HashSet<>();
        for (BatchResultErrorEntry error : response.failed()) {
            failed.add(error.id());
            log.warn("SNS refused outbox row {}: {} {}", error.id(), error.code(), error.message());
        }
        Long[] published = rows.stream().map(Row::id).filter(id -> !failed.contains(id.toString())).toArray(Long[]::new);
        jdbc.update("update outbox set published_at = now() where id = any(?)", (Object) published);
        if (!failed.isEmpty()) throw new IllegalStateException(failed.size() + " events were not published");
        return rows.size();
    }

    @Scheduled(cron = "0 15 4 * * *")
    void deleteOld() {
        int deleted = jdbc.update("delete from outbox where published_at < now() - interval '7 days'");
        log.info("Deleted {} published outbox rows", deleted);
    }

    @Override
    public void start() {
        if (settings.enabled()) thread = Thread.ofVirtual().name("outbox-publisher").start(this::run);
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

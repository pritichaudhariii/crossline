package dev.crossline.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.databind.json.JsonMapper;

/**
 * Long-polls one SQS queue on a virtual thread. A message is deleted only after its handler returned;
 * one that keeps failing is moved to the dead-letter queue by SQS.
 */
final class QueueConsumer {
    private static final Logger log = LoggerFactory.getLogger(QueueConsumer.class);

    private final SqsClient sqs;
    private final JsonMapper json;
    private final String queue;
    private final Consumer<AlertEvent> handler;
    private Thread thread;

    QueueConsumer(SqsClient sqs, JsonMapper json, String queue, Consumer<AlertEvent> handler) {
        this.sqs = sqs;
        this.json = json;
        this.queue = queue;
        this.handler = handler;
    }

    void start() {
        thread = Thread.ofVirtual().name("consumer-" + queue).start(this::run);
    }

    void stop() {
        if (thread != null) thread.interrupt();
    }

    private void run() {
        String url = null;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                if (url == null) url = sqs.getQueueUrl(b -> b.queueName(queue)).queueUrl();
                poll(url);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) return;
                log.error("Cannot read queue {}, trying again in 5 s", queue, e);
                try {
                    TimeUnit.SECONDS.sleep(5);
                } catch (InterruptedException stopped) {
                    return;
                }
            }
        }
    }

    private void poll(String url) {
        List<Message> messages = sqs.receiveMessage(b -> b.queueUrl(url).maxNumberOfMessages(10).waitTimeSeconds(20)).messages();
        List<DeleteMessageBatchRequestEntry> handled = new ArrayList<>();
        for (Message message : messages) {
            try {
                handler.accept(json.readValue(message.body(), AlertEvent.class));
                handled.add(DeleteMessageBatchRequestEntry.builder()
                        .id(Integer.toString(handled.size())).receiptHandle(message.receiptHandle()).build());
            } catch (RuntimeException e) {
                log.error("Cannot handle message {} from {}", message.messageId(), queue, e);
            }
        }
        if (!handled.isEmpty()) sqs.deleteMessageBatch(b -> b.queueUrl(url).entries(handled));
    }
}

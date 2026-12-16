package dev.crossline.bench;

import java.util.concurrent.TimeUnit;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishBatchRequest;
import software.amazon.awssdk.services.sns.model.PublishBatchRequestEntry;
import software.amazon.awssdk.services.sns.model.PublishBatchResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for SNS: accepts every request after a fixed time. It shows how the publisher copes with a
 * burst. It says nothing about how fast SNS itself is.
 */
final class TimedSns implements SnsClient {
    interface AcceptedListener {
        void accepted(String eventId, long answeredNanos);
    }

    private final long answerNanos;
    private final AcceptedListener listener;

    TimedSns(long answerNanos, AcceptedListener listener) {
        this.answerNanos = answerNanos;
        this.listener = listener;
    }

    @Override
    public PublishBatchResponse publishBatch(PublishBatchRequest request) {
        try {
            TimeUnit.NANOSECONDS.sleep(answerNanos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        long now = System.nanoTime();
        for (PublishBatchRequestEntry entry : request.publishBatchRequestEntries()) {
            listener.accepted(JsonMapper.shared().readTree(entry.message()).get("eventId").asString(), now);
        }
        return PublishBatchResponse.builder().build();
    }

    @Override
    public String serviceName() {
        return "sns";
    }

    @Override
    public void close() {}
}

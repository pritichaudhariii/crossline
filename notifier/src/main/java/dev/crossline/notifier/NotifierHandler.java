package dev.crossline.notifier;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.sns.SnsClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads fired alerts from the notify queue. Messages that fail are reported one by one, so SQS brings
 * back only those and moves the hopeless ones to the dead-letter queue.
 */
public final class NotifierHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {
    private static final JsonMapper JSON = JsonMapper.shared();

    private final SentLog log;
    private final Sender sender;

    /** Used by Lambda. The clients are created once per container and reused between invocations. */
    public NotifierHandler() {
        SdkHttpClient http = UrlConnectionHttpClient.create();
        this.log = new DynamoSentLog(DynamoDbClient.builder().httpClient(http).build(),
                System.getenv("SENT_TABLE"), Clock.systemUTC());
        this.sender = new AwsSender(SesClient.builder().httpClient(http).build(),
                SnsClient.builder().httpClient(http).build(), System.getenv("FROM_ADDRESS"));
    }

    NotifierHandler(SentLog log, Sender sender) {
        this.log = log;
        this.sender = sender;
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        LambdaLogger out = context.getLogger();
        List<BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            try {
                if (!deliver(JSON.readValue(message.getBody(), FiredAlert.class), out)) {
                    failures.add(new BatchItemFailure(message.getMessageId()));
                }
            } catch (RuntimeException e) {
                // The body holds an address or a phone number, so only the message id goes to the log.
                out.log("cannot handle message " + message.getMessageId() + ": " + e.getClass().getSimpleName() + "\n");
                failures.add(new BatchItemFailure(message.getMessageId()));
            }
        }
        return new SQSBatchResponse(failures);
    }

    /** @return false if any channel still has to be tried again */
    private boolean deliver(FiredAlert alert, LambdaLogger out) {
        boolean done = true;
        if (alert.email() != null) {
            done &= once(alert.eventId() + "/email", out, () -> sender.email(alert.email(), alert.headline(), alert.details()));
        }
        if (alert.phone() != null) {
            done &= once(alert.eventId() + "/sms", out, () -> sender.text(alert.phone(), "Crossline: " + alert.details()));
        }
        return done;
    }

    private boolean once(String delivery, LambdaLogger out, Runnable send) {
        switch (log.claim(delivery)) {
            case ALREADY_SENT -> {
                out.log("skipped " + delivery + ", already sent\n");
                return true;
            }
            case IN_PROGRESS -> {
                return false;
            }
            case GRANTED -> { }
        }
        try {
            send.run();
        } catch (RuntimeException e) {
            out.log("could not send " + delivery + ": " + e.getClass().getSimpleName() + "\n");
            log.release(delivery);
            return false;
        }
        log.markSent(delivery);
        out.log("sent " + delivery + "\n");
        return true;
    }
}

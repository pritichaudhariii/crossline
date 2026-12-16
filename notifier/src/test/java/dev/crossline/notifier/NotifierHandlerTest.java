package dev.crossline.notifier;

import static org.assertj.core.api.Assertions.assertThat;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NotifierHandlerTest {
    private final Map<String, Boolean> log = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final StringBuilder output = new StringBuilder();
    private boolean smsDown;

    private final NotifierHandler handler = new NotifierHandler(new SentLog() {
        @Override public Claim claim(String d) {
            Boolean done = log.putIfAbsent(d, false);
            return done == null ? Claim.GRANTED : done ? Claim.ALREADY_SENT : Claim.IN_PROGRESS;
        }
        @Override public void markSent(String d) { log.put(d, true); }
        @Override public void release(String d) { log.remove(d); }
    }, new Sender() {
        @Override public void email(String to, String subject, String body) { sent.add("email " + to + " | " + subject + " | " + body); }
        @Override public void text(String phone, String body) {
            if (smsDown) throw new IllegalStateException("carrier rejected " + phone);
            sent.add("sms " + phone + " | " + body);
        }
    });

    private static String alert(String id, String contact) {
        return """
                {"eventId":"%s","userId":1,"alertId":7,"symbol":"AAPL","direction":"ABOVE","threshold":187.0000,
                 "price":187.3050,"tradedAt":"2026-12-15T15:30:05.123456+00:00"%s}""".formatted(id, contact);
    }

    private List<String> handle(String... bodies) {
        SQSEvent event = new SQSEvent();
        List<SQSEvent.SQSMessage> messages = new ArrayList<>();
        for (int i = 0; i < bodies.length; i++) {
            SQSEvent.SQSMessage m = new SQSEvent.SQSMessage();
            m.setMessageId("m" + i);
            m.setBody(bodies[i]);
            messages.add(m);
        }
        event.setRecords(messages);
        return handler.handleRequest(event, new FakeContext()).getBatchItemFailures().stream()
                .map(BatchItemFailure::getItemIdentifier).toList();
    }

    @Test
    void writesAReadableMessage() {
        assertThat(handle(alert("7-1", ",\"email\":\"a@example.com\""))).isEmpty();
        assertThat(sent).containsExactly("email a@example.com | AAPL rose to $187.305 | "
                + "AAPL traded at $187.305 at 10:30:05 AM ET on Dec 15. Your alert was set at $187.00.");
    }

    @Test
    void sendsADuplicateOnlyOnce() {
        String message = alert("7-1", ",\"email\":\"a@example.com\"");
        assertThat(handle(message, message)).isEmpty();
        assertThat(handle(message)).isEmpty();
        assertThat(sent).hasSize(1);
    }

    @Test
    void retriesOnlyTheChannelThatFailed() {
        String both = alert("7-1", ",\"email\":\"a@example.com\",\"phone\":\"+14155550100\"");
        smsDown = true;
        assertThat(handle(both)).containsExactly("m0");
        smsDown = false;
        assertThat(handle(both)).isEmpty();
        assertThat(sent).hasSize(2).filteredOn(s -> s.startsWith("email")).hasSize(1);
    }

    @Test
    void oneBadMessageDoesNotFailTheBatchOrLeakIntoTheLog() {
        smsDown = true;
        assertThat(handle("not json a@example.com", alert("8-1", ",\"email\":\"b@example.com\""),
                alert("9-1", ",\"phone\":\"+14155550100\""))).containsExactly("m0", "m2");
        assertThat(sent).hasSize(1);
        assertThat(output).doesNotContain("example.com").doesNotContain("5550100");
    }

    @Test
    void waitsWhileAnotherInvocationIsSending() {
        log.put("7-1/email", false);
        assertThat(handle(alert("7-1", ",\"email\":\"a@example.com\""))).containsExactly("m0");
        assertThat(sent).isEmpty();
    }

    private final class FakeContext implements Context {
        @Override public LambdaLogger getLogger() {
            return new LambdaLogger() {
                @Override public void log(String message) { output.append(message); }
                @Override public void log(byte[] message) { output.append(new String(message)); }
            };
        }
        @Override public String getAwsRequestId() { return "test"; }
        @Override public String getLogGroupName() { return "test"; }
        @Override public String getLogStreamName() { return "test"; }
        @Override public String getFunctionName() { return "test"; }
        @Override public String getFunctionVersion() { return "1"; }
        @Override public String getInvokedFunctionArn() { return "test"; }
        @Override public CognitoIdentity getIdentity() { return null; }
        @Override public ClientContext getClientContext() { return null; }
        @Override public int getRemainingTimeInMillis() { return 1000; }
        @Override public int getMemoryLimitInMB() { return 512; }
    }
}

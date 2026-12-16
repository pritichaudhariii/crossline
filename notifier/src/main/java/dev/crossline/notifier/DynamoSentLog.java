package dev.crossline.notifier;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.ReturnValuesOnConditionCheckFailure;

/**
 * A claim holds for longer than the function may run. If an invocation dies in between, the claim
 * lapses and a later delivery of the same message sends it.
 */
final class DynamoSentLog implements SentLog {
    private static final Duration CLAIM = Duration.ofSeconds(90);
    private static final Duration KEEP = Duration.ofDays(7);

    private final DynamoDbClient dynamo;
    private final String table;
    private final Clock clock;

    DynamoSentLog(DynamoDbClient dynamo, String table, Clock clock) {
        this.dynamo = dynamo;
        this.table = table;
        this.clock = clock;
    }

    @Override
    public Claim claim(String delivery) {
        long now = clock.instant().getEpochSecond();
        try {
            dynamo.putItem(b -> b.tableName(table)
                    .item(Map.of("delivery", text(delivery), "sent", AttributeValue.fromBool(false),
                            "claimed_until", number(now + CLAIM.toSeconds()), "expires_at", number(now + KEEP.toSeconds())))
                    .conditionExpression("attribute_not_exists(delivery) or (sent = :no and claimed_until < :now)")
                    .expressionAttributeValues(Map.of(":no", AttributeValue.fromBool(false), ":now", number(now)))
                    .returnValuesOnConditionCheckFailure(ReturnValuesOnConditionCheckFailure.ALL_OLD));
            return Claim.GRANTED;
        } catch (ConditionalCheckFailedException e) {
            AttributeValue sent = e.hasItem() ? e.item().get("sent") : null;
            return sent != null && Boolean.TRUE.equals(sent.bool()) ? Claim.ALREADY_SENT : Claim.IN_PROGRESS;
        }
    }

    @Override
    public void markSent(String delivery) {
        dynamo.updateItem(b -> b.tableName(table).key(Map.of("delivery", text(delivery)))
                .updateExpression("set sent = :yes")
                .expressionAttributeValues(Map.of(":yes", AttributeValue.fromBool(true))));
    }

    @Override
    public void release(String delivery) {
        dynamo.deleteItem(b -> b.tableName(table).key(Map.of("delivery", text(delivery))));
    }

    private static AttributeValue text(String s) {
        return AttributeValue.fromS(s);
    }

    private static AttributeValue number(long n) {
        return AttributeValue.fromN(Long.toString(n));
    }
}

package dev.crossline.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * A fired alert as it travels through SNS and SQS. {@code email} and {@code phone} are present only if
 * the user asked for that channel.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AlertEvent(String eventId, long userId, long alertId, String symbol, String direction,
                         BigDecimal threshold, BigDecimal price, Instant tradedAt, String email, String phone) {

    public AlertEvent withoutContact() {
        return new AlertEvent(eventId, userId, alertId, symbol, direction, threshold, price, tradedAt, null, null);
    }
}

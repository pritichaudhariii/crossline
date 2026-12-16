package dev.crossline.notifier;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The message the service publishes. Only the fields used here. */
@JsonIgnoreProperties(ignoreUnknown = true)
record FiredAlert(String eventId, String symbol, String direction, BigDecimal threshold, BigDecimal price,
                  Instant tradedAt, String email, String phone) {

    private static final DateTimeFormatter NEW_YORK_TIME =
            DateTimeFormatter.ofPattern("h:mm:ss a 'ET on' MMM d", Locale.US).withZone(ZoneId.of("America/New_York"));

    String headline() {
        return "%s %s %s".formatted(symbol, direction.equals("ABOVE") ? "rose to" : "fell to", dollars(price));
    }

    String details() {
        return "%s traded at %s at %s. Your alert was set at %s.".formatted(
                symbol, dollars(price), NEW_YORK_TIME.format(tradedAt), dollars(threshold));
    }

    /** Two decimals, or up to four when the price has them. */
    private static String dollars(BigDecimal amount) {
        BigDecimal plain = amount.stripTrailingZeros();
        return "$" + plain.setScale(Math.clamp(plain.scale(), 2, 4), RoundingMode.HALF_EVEN).toPlainString();
    }
}

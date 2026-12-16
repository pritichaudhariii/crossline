package dev.crossline.evaluation;

import dev.crossline.engine.Price;
import dev.crossline.engine.Trade;
import java.math.BigDecimal;
import java.time.Instant;

public record Quote(String symbol, BigDecimal price, Instant tradedAt) {
    public static Quote of(Trade trade) {
        return new Quote(trade.symbol(), Price.toDecimal(trade.price()), Instant.ofEpochSecond(0, trade.tradedAtEpochNanos()));
    }
}

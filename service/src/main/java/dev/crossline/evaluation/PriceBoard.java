package dev.crossline.evaluation;

import dev.crossline.engine.Trade;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** The last trade of every symbol. Written by the evaluator thread, read by everyone. */
@Component
public class PriceBoard {
    private final Map<String, Trade> last = new ConcurrentHashMap<>();
    private final Set<String> changed = ConcurrentHashMap.newKeySet();

    void update(Trade trade) {
        last.put(trade.symbol(), trade);
        changed.add(trade.symbol());
    }

    public OptionalLong lastPrice(String symbol) {
        Trade trade = last.get(symbol);
        return trade == null ? OptionalLong.empty() : OptionalLong.of(trade.price());
    }

    public Trade lastTrade(String symbol) {
        return last.get(symbol);
    }

    /** The last trade of each symbol that traded since the previous call. */
    public List<Trade> takeChanged() {
        List<Trade> trades = new ArrayList<>();
        for (String symbol : changed) {
            // Remove before reading: a trade landing in between is picked up now or marked again, never missed.
            changed.remove(symbol);
            trades.add(last.get(symbol));
        }
        return trades;
    }
}

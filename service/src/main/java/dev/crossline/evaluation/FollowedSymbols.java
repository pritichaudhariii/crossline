package dev.crossline.evaluation;

import dev.crossline.feed.TradeFeed;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Keeps the feed subscribed to every symbol that has an alert or is on a watchlist. */
@Component
public class FollowedSymbols {
    private final JdbcTemplate jdbc;
    private final TradeFeed feed;
    private volatile Set<String> current = Set.of();

    FollowedSymbols(JdbcTemplate jdbc, TradeFeed feed) {
        this.jdbc = jdbc;
        this.feed = feed;
    }

    /** Throws if the feed cannot deliver the symbol, or has no room for another one. */
    public void requireAvailable(String symbol) {
        if (!feed.supports(symbol)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, symbol + " is not available on this feed.");
        }
        Set<String> now = current;
        if (!now.contains(symbol) && now.size() >= feed.maxSymbols()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The market-data plan covers " + feed.maxSymbols() + " symbols and all of them are in use.");
        }
    }

    public synchronized void refresh() {
        Set<String> symbols = new TreeSet<>(jdbc.queryForList(
                "select symbol from alert union select symbol from watchlist_symbol", String.class));
        if (!symbols.equals(current)) {
            current = symbols;
            feed.follow(symbols);
        }
    }
}

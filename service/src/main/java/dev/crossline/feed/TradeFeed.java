package dev.crossline.feed;

import java.util.Set;

/** A source of trades. Implementations push into {@link TradeSink} from their own thread. */
public interface TradeFeed {
    void start();

    /** Replaces the set of symbols to receive. Called again whenever alerts or watchlists change it. */
    void follow(Set<String> symbols);

    /** @return false if this feed can never deliver the symbol */
    boolean supports(String symbol);

    /** How many symbols can be followed at once. */
    int maxSymbols();

    void stop();
}

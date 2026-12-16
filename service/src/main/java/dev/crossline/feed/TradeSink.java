package dev.crossline.feed;

import dev.crossline.engine.Trade;

public interface TradeSink {
    /** Blocks when the evaluator is behind, which pushes back on the feed instead of dropping trades. */
    void accept(Trade trade) throws InterruptedException;
}

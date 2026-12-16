package dev.crossline.engine;

/**
 * One trade from the feed.
 *
 * @param price in 1/10,000 dollars, see {@link Price}
 * @param tradedAtEpochNanos exchange timestamp
 * @param receivedNanos {@link System#nanoTime()} when it reached this process; latency is measured from here
 */
public record Trade(String symbol, long price, long tradedAtEpochNanos, long receivedNanos) {}

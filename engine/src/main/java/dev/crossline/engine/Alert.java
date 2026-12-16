package dev.crossline.engine;

import java.util.Objects;

/**
 * One price-level alert as the matchers see it.
 *
 * <p>An alert is either armed or waiting. An armed alert fires when the price reaches its threshold,
 * and then waits. It is armed again only once the price has moved back to {@link #rearmLevel()}, so a
 * price hovering around the threshold fires it once and not on every trade.
 *
 * <p>Instances are mutable and owned by a single matcher, which is only ever used from one thread.
 */
public final class Alert {
    private final long id;
    private final String symbol;
    private final Direction direction;
    private final long threshold;
    private final long rearmLevel;
    private boolean armed;
    private int firings;

    /**
     * @param band how far back past the threshold the price must move to arm the alert again; at least
     *     one price unit, otherwise a single price could both fire an alert and arm it
     * @param firings how many times it has already fired; numbers the next firing
     */
    public Alert(long id, String symbol, Direction direction, long threshold, long band, boolean armed, int firings) {
        if (threshold <= 0) throw new IllegalArgumentException("threshold must be positive: " + threshold);
        if (band < 1) throw new IllegalArgumentException("band must be at least one price unit: " + band);
        this.id = id;
        this.symbol = Objects.requireNonNull(symbol);
        this.direction = Objects.requireNonNull(direction);
        this.threshold = threshold;
        this.rearmLevel = direction == Direction.ABOVE ? threshold - band : threshold + band;
        this.armed = armed;
        this.firings = firings;
    }

    public long id() { return id; }
    public String symbol() { return symbol; }
    public Direction direction() { return direction; }
    public long threshold() { return threshold; }
    public long rearmLevel() { return rearmLevel; }
    public boolean armed() { return armed; }
    public int firings() { return firings; }

    boolean shouldFire(long price) {
        return armed && (direction == Direction.ABOVE ? price >= threshold : price <= threshold);
    }

    boolean shouldRearm(long price) {
        return !armed && (direction == Direction.ABOVE ? price <= rearmLevel : price >= rearmLevel);
    }

    void fire() {
        armed = false;
        firings++;
    }

    void rearm() {
        armed = true;
    }
}

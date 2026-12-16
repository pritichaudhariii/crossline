package dev.crossline.engine;

/**
 * An alert fired or was armed again.
 *
 * @param firing for FIRED, which firing this is (1, 2, ...); together with the alert id it names the
 *     event, so the same firing always has the same id no matter how often it is retried
 * @param decidedNanos {@link System#nanoTime()} when the matcher decided
 */
public record Transition(Kind kind, long alertId, int firing, long price, Trade trade, long decidedNanos) {

    public enum Kind { FIRED, REARMED }

    public String eventId() {
        return alertId + "-" + firing;
    }
}

package dev.crossline.engine;

/**
 * Decides which alerts a trade fires or re-arms. Implementations are not thread-safe: the
 * {@link Evaluator} thread is the only caller.
 */
public interface AlertMatcher {

    /** Receives the state changes caused by one trade. */
    interface Listener {
        void fired(Alert alert, long price);

        void rearmed(Alert alert, long price);
    }

    void add(Alert alert);

    /** @return false if the alert is not known */
    boolean remove(long alertId);

    void onTrade(String symbol, long price, Listener listener);

    int size();
}

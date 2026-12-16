package dev.crossline.engine;

import java.util.ArrayList;
import java.util.List;

/** The first version: one list, read end to end on every trade. Kept as the benchmark baseline. */
public final class FullScanMatcher implements AlertMatcher {
    private final List<Alert> alerts = new ArrayList<>();

    @Override
    public void add(Alert alert) {
        alerts.add(alert);
    }

    @Override
    public boolean remove(long alertId) {
        return alerts.removeIf(a -> a.id() == alertId);
    }

    @Override
    public void onTrade(String symbol, long price, Listener listener) {
        for (Alert alert : alerts) {
            if (alert.symbol().equals(symbol)) {
                SymbolScanMatcher.check(alert, price, listener);
            }
        }
    }

    @Override
    public int size() {
        return alerts.size();
    }
}

package dev.crossline.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The obvious fix: group alerts by symbol and read only that symbol's list. In the benchmark to show
 * how much of the gain comes from grouping and how much from sorting.
 */
public final class SymbolScanMatcher implements AlertMatcher {
    private final Map<String, List<Alert>> bySymbol = new HashMap<>();
    private final Map<Long, Alert> byId = new HashMap<>();

    @Override
    public void add(Alert alert) {
        if (byId.putIfAbsent(alert.id(), alert) != null) throw new IllegalArgumentException("duplicate alert " + alert.id());
        bySymbol.computeIfAbsent(alert.symbol(), s -> new ArrayList<>()).add(alert);
    }

    @Override
    public boolean remove(long alertId) {
        Alert alert = byId.remove(alertId);
        if (alert == null) return false;
        bySymbol.computeIfPresent(alert.symbol(), (s, list) -> {
            list.remove(alert);
            return list.isEmpty() ? null : list;
        });
        return true;
    }

    @Override
    public void onTrade(String symbol, long price, Listener listener) {
        List<Alert> alerts = bySymbol.get(symbol);
        if (alerts == null) return;
        for (Alert alert : alerts) {
            check(alert, price, listener);
        }
    }

    @Override
    public int size() {
        return byId.size();
    }

    static void check(Alert alert, long price, Listener listener) {
        if (alert.shouldFire(price)) {
            alert.fire();
            listener.fired(alert, price);
        } else if (alert.shouldRearm(price)) {
            alert.rearm();
            listener.rearmed(alert, price);
        }
    }
}

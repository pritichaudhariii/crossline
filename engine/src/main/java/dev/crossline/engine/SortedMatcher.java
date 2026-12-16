package dev.crossline.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Keeps each symbol's price levels sorted, so a trade reads only the levels it has reached.
 *
 * <p>Every alert waits on exactly one level at a time: its threshold while armed, its re-arm level
 * after it has fired. Some levels trigger on the way up (armed ABOVE, waiting BELOW) and some on the
 * way down (armed BELOW, waiting ABOVE), so a symbol has two maps. A trade takes entries off the near
 * end of each map until the next level is out of reach. Most trades reach none and cost two lookups;
 * a trade that reaches k alerts costs O(k log n).
 */
public final class SortedMatcher implements AlertMatcher {
    private final Map<String, Levels> bySymbol = new HashMap<>();
    private final Map<Long, Alert> byId = new HashMap<>();

    private static final class Levels {
        final NavigableMap<Long, List<Alert>> rising = new TreeMap<>();
        final NavigableMap<Long, List<Alert>> falling = new TreeMap<>();

        NavigableMap<Long, List<Alert>> sideOf(Alert a) {
            return (a.direction() == Direction.ABOVE) == a.armed() ? rising : falling;
        }

        void insert(Alert a) {
            sideOf(a).computeIfAbsent(levelOf(a), l -> new ArrayList<>(1)).add(a);
        }

        void delete(Alert a) {
            sideOf(a).computeIfPresent(levelOf(a), (l, list) -> {
                list.remove(a);
                return list.isEmpty() ? null : list;
            });
        }

        boolean isEmpty() {
            return rising.isEmpty() && falling.isEmpty();
        }

        static long levelOf(Alert a) {
            return a.armed() ? a.threshold() : a.rearmLevel();
        }
    }

    @Override
    public void add(Alert alert) {
        if (byId.putIfAbsent(alert.id(), alert) != null) throw new IllegalArgumentException("duplicate alert " + alert.id());
        bySymbol.computeIfAbsent(alert.symbol(), s -> new Levels()).insert(alert);
    }

    @Override
    public boolean remove(long alertId) {
        Alert alert = byId.remove(alertId);
        if (alert == null) return false;
        Levels levels = bySymbol.get(alert.symbol());
        levels.delete(alert);
        if (levels.isEmpty()) bySymbol.remove(alert.symbol());
        return true;
    }

    @Override
    public void onTrade(String symbol, long price, Listener listener) {
        Levels levels = bySymbol.get(symbol);
        if (levels == null) return;
        // An alert taken here goes back in at a level this price has not reached (the band is at least
        // one unit), so neither loop can meet the same alert twice.
        Map.Entry<Long, List<Alert>> next;
        while ((next = levels.rising.firstEntry()) != null && next.getKey() <= price) {
            levels.rising.pollFirstEntry();
            flip(levels, next.getValue(), price, listener);
        }
        while ((next = levels.falling.lastEntry()) != null && next.getKey() >= price) {
            levels.falling.pollLastEntry();
            flip(levels, next.getValue(), price, listener);
        }
    }

    private static void flip(Levels levels, List<Alert> reached, long price, Listener listener) {
        for (Alert alert : reached) {
            if (alert.armed()) {
                alert.fire();
                levels.insert(alert);
                listener.fired(alert, price);
            } else {
                alert.rearm();
                levels.insert(alert);
                listener.rearmed(alert, price);
            }
        }
    }

    @Override
    public int size() {
        return byId.size();
    }
}

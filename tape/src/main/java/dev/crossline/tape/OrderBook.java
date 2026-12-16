package dev.crossline.tape;

/**
 * Open orders by reference number: price and shares packed into one long. A full day has hundreds of
 * millions of order messages, so this is a primitive open-addressing table and not a HashMap.
 * Reference number 0 is not used by the exchange and marks an empty slot.
 */
final class OrderBook {
    private long[] keys;
    private long[] values;
    private int mask;
    private int size;

    OrderBook(int initialCapacity) {
        int capacity = Integer.highestOneBit(Math.max(16, initialCapacity) - 1) << 1;
        keys = new long[capacity];
        values = new long[capacity];
        mask = capacity - 1;
    }

    static int price(long value) {
        return (int) (value >>> 32);
    }

    static int shares(long value) {
        return (int) value;
    }

    void put(long ref, int price, int shares) {
        if (size * 2 >= keys.length) grow();
        int i = slot(ref);
        while (keys[i] != 0 && keys[i] != ref) i = (i + 1) & mask;
        if (keys[i] == 0) size++;
        keys[i] = ref;
        values[i] = ((long) price << 32) | (shares & 0xFFFFFFFFL);
    }

    /** @return the packed price and shares, or 0 if the order is not open */
    long get(long ref) {
        int i = find(ref);
        return i < 0 ? 0 : values[i];
    }

    /** Takes shares off an order and drops it once none are left. */
    void reduce(long ref, int by) {
        int i = find(ref);
        if (i < 0) return;
        int left = shares(values[i]) - by;
        if (left <= 0) removeAt(i);
        else values[i] = (values[i] & 0xFFFFFFFF00000000L) | left;
    }

    void remove(long ref) {
        int i = find(ref);
        if (i >= 0) removeAt(i);
    }

    int size() {
        return size;
    }

    private int find(long ref) {
        int i = slot(ref);
        while (keys[i] != 0) {
            if (keys[i] == ref) return i;
            i = (i + 1) & mask;
        }
        return -1;
    }

    /** Closes the gap by moving back later entries of the same probe run, so no tombstones build up. */
    private void removeAt(int gap) {
        size--;
        int i = gap;
        while (true) {
            i = (i + 1) & mask;
            if (keys[i] == 0) break;
            int home = slot(keys[i]);
            if (((i - home) & mask) >= ((i - gap) & mask)) {
                keys[gap] = keys[i];
                values[gap] = values[i];
                gap = i;
            }
        }
        keys[gap] = 0;
    }

    private void grow() {
        long[] oldKeys = keys;
        long[] oldValues = values;
        keys = new long[oldKeys.length * 2];
        values = new long[keys.length];
        mask = keys.length - 1;
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != 0) put(oldKeys[i], price(oldValues[i]), shares(oldValues[i]));
        }
    }

    private int slot(long ref) {
        long h = ref * 0x9E3779B97F4A7C15L;
        return (int) (h >>> 32) & mask;
    }
}

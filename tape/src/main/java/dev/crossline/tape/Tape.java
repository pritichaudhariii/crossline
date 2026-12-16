package dev.crossline.tape;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** A day of trades in time order, held as arrays: 14 bytes per trade, so a full day fits in memory. */
public final class Tape {
    private static final int MAGIC = 0x58544150; // "XTAP"

    private final String[] symbols;
    private final int size;
    private final long[] nanos;
    private final short[] symbol;
    private final int[] price;

    private Tape(String[] symbols, int size, long[] nanos, short[] symbol, int[] price) {
        this.symbols = symbols;
        this.size = size;
        this.nanos = nanos;
        this.symbol = symbol;
        this.price = price;
    }

    public int size() { return size; }
    public int symbolCount() { return symbols.length; }
    public String symbolName(int index) { return symbols[index]; }

    /** Nanoseconds since midnight, New York time. */
    public long nanosAt(int i) { return nanos[i]; }
    public int symbolIndexAt(int i) { return symbol[i] & 0xFFFF; }
    public String symbolAt(int i) { return symbols[symbolIndexAt(i)]; }
    public int priceAt(int i) { return price[i]; }

    /** Trades with from <= time < to. */
    public Tape between(long fromNanos, long toNanos) {
        int from = lowerBound(fromNanos);
        int to = lowerBound(toNanos);
        return new Tape(symbols, to - from, Arrays.copyOfRange(nanos, from, to),
                Arrays.copyOfRange(symbol, from, to), Arrays.copyOfRange(price, from, to));
    }

    private int lowerBound(long t) {
        int lo = 0;
        int hi = size;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (nanos[mid] < t) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    public void write(Path file) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(Files.newOutputStream(file), 1 << 16), 1 << 16))) {
            out.writeInt(MAGIC);
            out.writeInt(symbols.length);
            for (String s : symbols) out.writeUTF(s);
            out.writeInt(size);
            for (int i = 0; i < size; i++) {
                out.writeLong(nanos[i]);
                out.writeShort(symbol[i]);
                out.writeInt(price[i]);
            }
        }
    }

    public static Tape read(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(file), 1 << 16), 1 << 16))) {
            if (in.readInt() != MAGIC) throw new IOException(file + " is not a trade tape");
            String[] symbols = new String[in.readInt()];
            for (int i = 0; i < symbols.length; i++) symbols[i] = in.readUTF();
            int size = in.readInt();
            long[] nanos = new long[size];
            short[] symbol = new short[size];
            int[] price = new int[size];
            for (int i = 0; i < size; i++) {
                nanos[i] = in.readLong();
                symbol[i] = in.readShort();
                price[i] = in.readInt();
            }
            return new Tape(symbols, size, nanos, symbol, price);
        }
    }

    public static final class Builder {
        private final Map<String, Integer> index = new HashMap<>();
        private final List<String> names = new ArrayList<>();
        private long[] nanos = new long[1 << 16];
        private short[] symbol = new short[1 << 16];
        private int[] price = new int[1 << 16];
        private int size;

        public Builder add(long atNanos, String name, int tradePrice) {
            if (size > 0 && atNanos < nanos[size - 1]) {
                throw new IllegalArgumentException("trades must be added in time order");
            }
            if (size == nanos.length) {
                nanos = Arrays.copyOf(nanos, size * 2);
                symbol = Arrays.copyOf(symbol, size * 2);
                price = Arrays.copyOf(price, size * 2);
            }
            Integer i = index.get(name);
            if (i == null) {
                i = names.size();
                if (i > 0xFFFF) throw new IllegalStateException("too many symbols");
                index.put(name, i);
                names.add(name);
            }
            nanos[size] = atNanos;
            symbol[size] = i.shortValue();
            price[size] = tradePrice;
            size++;
            return this;
        }

        public Tape build() {
            return new Tape(names.toArray(String[]::new), size, Arrays.copyOf(nanos, size),
                    Arrays.copyOf(symbol, size), Arrays.copyOf(price, size));
        }
    }
}

package dev.crossline.tape;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reads a Nasdaq TotalView-ITCH 5.0 file and reports every trade in it.
 *
 * <p>ITCH is an order feed. An execution ('E') carries only the reference number of the resting
 * order, so its price has to be looked up from the order that was added earlier, which means
 * following adds, replacements, cancels and deletes for the whole day. Executions at another price
 * ('C'), trades against hidden orders ('P') and auction crosses ('Q') carry their own price.
 *
 * <p>Executions flagged as non-printable are skipped: the same shares are reported again in the cross.
 *
 * <p>Format: https://www.nasdaqtrader.com/content/technicalsupport/specifications/dataproducts/NQTVITCHspecification.pdf
 */
public final class ItchTradeDecoder {

    public interface TradeHandler {
        /** @param price in 1/10,000 dollars */
        void onTrade(long nanosSinceMidnight, String symbol, int price, int shares) throws IOException;
    }

    private final String[] symbols = new String[65_536];
    private final OrderBook orders = new OrderBook(1 << 22);
    private long messages;

    public long messages() {
        return messages;
    }

    int openOrders() {
        return orders.size();
    }

    public void decode(InputStream raw, TradeHandler handler) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 20));
        byte[] m = new byte[65_536];
        while (true) {
            int length;
            try {
                length = in.readUnsignedShort();
            } catch (EOFException end) {
                return;
            }
            if (length == 0) continue;
            in.readFully(m, 0, length);
            messages++;
            onMessage(m, handler);
        }
    }

    private void onMessage(byte[] m, TradeHandler handler) throws IOException {
        // Common header: type (1), stock locate (2), tracking number (2), timestamp (6)
        switch (m[0]) {
            case 'R' -> symbols[u16(m, 1)] = new String(m, 11, 8, StandardCharsets.US_ASCII).trim();
            case 'A', 'F' -> orders.put(i64(m, 11), i32(m, 32), i32(m, 20));
            case 'U' -> {
                orders.remove(i64(m, 11));
                orders.put(i64(m, 19), i32(m, 31), i32(m, 27));
            }
            case 'X' -> orders.reduce(i64(m, 11), i32(m, 19));
            case 'D' -> orders.remove(i64(m, 11));
            case 'E' -> {
                long ref = i64(m, 11);
                int shares = i32(m, 19);
                long order = orders.get(ref);
                if (order != 0) trade(m, OrderBook.price(order), shares, handler);
                orders.reduce(ref, shares);
            }
            case 'C' -> {
                int shares = i32(m, 19);
                if (m[31] == 'Y') trade(m, i32(m, 32), shares, handler);
                orders.reduce(i64(m, 11), shares);
            }
            case 'P' -> trade(m, i32(m, 32), i32(m, 20), handler);
            case 'Q' -> trade(m, i32(m, 27), (int) Math.min(i64(m, 11), Integer.MAX_VALUE), handler);
            default -> { }
        }
    }

    private void trade(byte[] m, int price, int shares, TradeHandler handler) throws IOException {
        if (shares > 0 && price > 0) handler.onTrade(u48(m, 5), symbols[u16(m, 1)], price, shares);
    }

    private static int u16(byte[] b, int at) {
        return (b[at] & 0xFF) << 8 | (b[at + 1] & 0xFF);
    }

    private static int i32(byte[] b, int at) {
        return u16(b, at) << 16 | u16(b, at + 2);
    }

    private static long u48(byte[] b, int at) {
        return (long) u16(b, at) << 32 | (i32(b, at + 2) & 0xFFFFFFFFL);
    }

    private static long i64(byte[] b, int at) {
        return (long) i32(b, at) << 32 | (i32(b, at + 4) & 0xFFFFFFFFL);
    }
}

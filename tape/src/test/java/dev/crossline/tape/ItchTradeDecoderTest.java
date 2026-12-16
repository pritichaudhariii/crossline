package dev.crossline.tape;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Builds ITCH messages byte by byte from the field offsets in the specification. */
class ItchTradeDecoderTest {
    private final ByteArrayOutputStream file = new ByteArrayOutputStream();

    private ByteBuffer message(char type, int length, long nanos) {
        ByteBuffer b = ByteBuffer.allocate(length);
        b.put((byte) type).putShort((short) 42).putShort((short) 0);
        b.putShort((short) (nanos >>> 32)).putInt((int) nanos);
        return b;
    }

    private void write(ByteBuffer b) {
        assertThat(b.hasRemaining()).as("message filled exactly").isFalse();
        file.write(b.capacity() >>> 8);
        file.write(b.capacity());
        file.writeBytes(b.array());
    }

    private static byte[] ascii(String s, int width) {
        return String.format("%-" + width + "s", s).getBytes(StandardCharsets.US_ASCII);
    }

    private void directory() {
        write(message('R', 39, 1).put(ascii("AAPL", 8)).put(new byte[20]));
    }

    private void add(long ref, int shares, int price) {
        write(message('A', 36, 2).putLong(ref).put((byte) 'B').putInt(shares).put(ascii("AAPL", 8)).putInt(price));
    }

    private void execute(long nanos, long ref, int shares) {
        write(message('E', 31, nanos).putLong(ref).putInt(shares).putLong(9));
    }

    private List<String> decode(ItchTradeDecoder decoder) throws Exception {
        List<String> trades = new ArrayList<>();
        decoder.decode(new ByteArrayInputStream(file.toByteArray()),
                (nanos, symbol, price, shares) -> trades.add(nanos + " " + symbol + " " + price + " x" + shares));
        return trades;
    }

    @Test
    void pricesAnExecutionFromTheOrderItFilled() throws Exception {
        directory();
        add(1001, 300, 1_873_000);
        execute(34_200_000_000_123L, 1001, 100);
        execute(34_200_000_000_456L, 1001, 200);
        execute(34_200_000_000_789L, 1001, 50); // the order is used up: no price, no trade
        ItchTradeDecoder decoder = new ItchTradeDecoder();
        assertThat(decode(decoder)).containsExactly(
                "34200000000123 AAPL 1873000 x100", "34200000000456 AAPL 1873000 x200");
        assertThat(decoder.openOrders()).isZero();
    }

    @Test
    void followsReplacementsCancelsAndDeletes() throws Exception {
        directory();
        add(1, 100, 1_000_000);
        write(message('U', 35, 3).putLong(1).putLong(2).putInt(80).putInt(1_010_000));
        write(message('X', 23, 4).putLong(2).putInt(30));
        execute(5, 2, 50);
        add(3, 10, 990_000);
        write(message('D', 19, 6).putLong(3));
        execute(7, 3, 10);
        ItchTradeDecoder decoder = new ItchTradeDecoder();
        assertThat(decode(decoder)).containsExactly("5 AAPL 1010000 x50");
        assertThat(decoder.openOrders()).isZero();
    }

    @Test
    void readsTradesThatCarryTheirOwnPrice() throws Exception {
        directory();
        add(1, 100, 1_000_000);
        write(message('C', 36, 5).putLong(1).putInt(40).putLong(9).put((byte) 'Y').putInt(1_000_500));
        write(message('C', 36, 6).putLong(1).putInt(40).putLong(9).put((byte) 'N').putInt(1_000_600));
        write(message('P', 44, 7).putLong(0).put((byte) 'B').putInt(25).put(ascii("AAPL", 8)).putInt(1_000_700).putLong(9));
        write(message('Q', 40, 8).putLong(5_000).put(ascii("AAPL", 8)).putInt(1_000_800).putLong(9).put((byte) 'O'));
        write(message('Q', 40, 9).putLong(0).put(ascii("AAPL", 8)).putInt(0).putLong(9).put((byte) 'C'));
        assertThat(decode(new ItchTradeDecoder())).containsExactly(
                "5 AAPL 1000500 x40", "7 AAPL 1000700 x25", "8 AAPL 1000800 x5000");
    }
}

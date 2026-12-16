package dev.crossline.tape;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class OrderBookTest {

    @Test
    void behavesLikeAHashMapUnderRandomOperations() {
        Random random = new Random(7);
        OrderBook book = new OrderBook(16);
        Map<Long, int[]> expected = new HashMap<>();
        for (int i = 0; i < 500_000; i++) {
            long ref = 1 + random.nextInt(5_000);
            switch (random.nextInt(4)) {
                case 0, 1 -> {
                    int price = 1 + random.nextInt(2_000_000_000);
                    int shares = 1 + random.nextInt(1_000);
                    book.put(ref, price, shares);
                    expected.put(ref, new int[] {price, shares});
                }
                case 2 -> {
                    book.remove(ref);
                    expected.remove(ref);
                }
                default -> {
                    int by = 1 + random.nextInt(500);
                    book.reduce(ref, by);
                    expected.computeIfPresent(ref, (k, v) -> v[1] <= by ? null : new int[] {v[0], v[1] - by});
                }
            }
            assertThat(book.size()).isEqualTo(expected.size());
        }
        for (long ref = 1; ref <= 5_000; ref++) {
            long got = book.get(ref);
            int[] want = expected.get(ref);
            if (want == null) assertThat(got).isZero();
            else assertThat(new int[] {OrderBook.price(got), OrderBook.shares(got)}).containsExactly(want);
        }
    }
}

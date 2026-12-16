package dev.crossline.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Drives the three matchers with the same random trades, additions and removals. Every trade has to
 * produce the same firings from all of them, otherwise the benchmark compares different programs.
 */
class MatcherEquivalenceTest {
    private static final String[] SYMBOLS = {"A", "B", "C", "D"};

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20})
    void allMatchersAgree(long seed) {
        Random random = new Random(seed);
        List<AlertMatcher> matchers = List.of(new FullScanMatcher(), new SymbolScanMatcher(), new SortedMatcher());
        long[] price = {1000, 1000, 1000, 1000};
        long nextId = 1;
        int transitions = 0;

        for (int step = 0; step < 20_000; step++) {
            int roll = random.nextInt(100);
            if (roll < 4) {
                long id = nextId++;
                String symbol = SYMBOLS[random.nextInt(4)];
                Direction direction = random.nextBoolean() ? Direction.ABOVE : Direction.BELOW;
                long threshold = 900 + random.nextInt(200);
                long band = 1 + random.nextInt(20);
                boolean armed = random.nextBoolean();
                for (AlertMatcher m : matchers) m.add(new Alert(id, symbol, direction, threshold, band, armed, 0));
            } else if (roll < 6) {
                long id = 1 + random.nextLong(nextId);
                boolean expected = matchers.get(0).remove(id);
                for (AlertMatcher m : matchers.subList(1, 3)) assertThat(m.remove(id)).isEqualTo(expected);
            } else {
                int s = random.nextInt(4);
                int size = random.nextInt(50) == 0 ? 60 : 4; // mostly small moves, now and then a gap
                price[s] = Math.clamp(price[s] + random.nextInt(2 * size + 1) - size, 850, 1150);
                List<String> expected = play(matchers.get(0), SYMBOLS[s], price[s]);
                for (AlertMatcher m : matchers.subList(1, 3)) {
                    assertThat(play(m, SYMBOLS[s], price[s])).as("step %d", step).isEqualTo(expected);
                }
                transitions += expected.size();
            }
        }
        assertThat(transitions).as("the walk has to exercise the rules").isGreaterThan(1000);
    }

    private static List<String> play(AlertMatcher matcher, String symbol, long price) {
        List<String> log = new ArrayList<>();
        matcher.onTrade(symbol, price, new AlertMatcher.Listener() {
            @Override public void fired(Alert a, long p) { log.add("fire " + a.id() + "#" + a.firings()); }
            @Override public void rearmed(Alert a, long p) { log.add("arm " + a.id()); }
        });
        Collections.sort(log);
        return log;
    }
}

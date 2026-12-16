package dev.crossline.bench;

import dev.crossline.engine.Direction;
import dev.crossline.tape.Tape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Made-up alerts for a recorded day. Symbols are drawn in proportion to how often they trade, because
 * people set alerts on the stocks everyone watches. Thresholds sit on both sides of the day's first
 * price at exponentially distributed distances. Nothing about the rest of the day is used, so how many
 * alerts fire is decided by the market and not by the generator.
 */
final class AlertPopulation {
    record Spec(String symbol, Direction direction, long threshold, long band) {}

    private static final double MEAN_DISTANCE = 0.03;
    private static final double MIN_DISTANCE = 0.001;
    private static final double BAND = 0.0025;
    private static final long ONE_CENT = 100;

    private AlertPopulation() {}

    static List<Spec> generate(Tape tape, int count, long seed) {
        long[] firstPrice = new long[tape.symbolCount()];
        long[] cumulative = new long[tape.symbolCount()];
        for (int i = 0; i < tape.size(); i++) {
            int s = tape.symbolIndexAt(i);
            if (firstPrice[s] == 0) firstPrice[s] = tape.priceAt(i);
            cumulative[s]++;
        }
        for (int s = 1; s < cumulative.length; s++) cumulative[s] += cumulative[s - 1];

        Random random = new Random(seed);
        List<Spec> specs = new ArrayList<>(count);
        while (specs.size() < count) {
            int s = upperBound(cumulative, random.nextLong(tape.size()));
            double distance = MIN_DISTANCE - MEAN_DISTANCE * Math.log(1 - random.nextDouble());
            Direction direction = random.nextBoolean() ? Direction.ABOVE : Direction.BELOW;
            double raw = firstPrice[s] * (direction == Direction.ABOVE ? 1 + distance : 1 - distance);
            long threshold = Math.round(raw / ONE_CENT) * ONE_CENT;
            if (threshold < ONE_CENT) continue;
            specs.add(new Spec(tape.symbolName(s), direction, threshold, Math.max(ONE_CENT, Math.round(threshold * BAND))));
        }
        return specs;
    }

    /** First index whose value is greater than the key. */
    private static int upperBound(long[] sorted, long key) {
        int at = Arrays.binarySearch(sorted, key + 1);
        if (at < 0) return -at - 1;
        while (at > 0 && sorted[at - 1] == sorted[at]) at--;
        return at;
    }
}

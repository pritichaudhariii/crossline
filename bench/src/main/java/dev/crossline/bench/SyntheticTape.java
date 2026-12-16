package dev.crossline.bench;

import dev.crossline.tape.Tape;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Random;

/**
 * Writes a made-up tape, to try the replay without the Nasdaq download and to test it in CI. Results
 * in this repository never come from it.
 */
public final class SyntheticTape {
    private SyntheticTape() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: SyntheticTape OUTPUT.tape TRADES");
            System.exit(2);
        }
        generate(Integer.parseInt(args[1]), 1).write(Path.of(args[0]));
    }

    /** Spread evenly over 09:30 to 16:00, over 500 symbols of which a few trade most. */
    static Tape generate(int trades, long seed) {
        Random random = new Random(seed);
        long open = 34_200_000_000_000L;
        long session = 23_400_000_000_000L;
        double[] price = new double[500];
        for (int s = 0; s < price.length; s++) price[s] = 10 + random.nextInt(400);
        Tape.Builder tape = new Tape.Builder();
        for (int i = 0; i < trades; i++) {
            int s = (int) (price.length * Math.pow(random.nextDouble(), 3));
            price[s] *= Math.exp(0.0008 * random.nextGaussian());
            tape.add(open + session / trades * i, "SYM" + s, (int) Math.round(price[s] * 100) * 100);
        }
        return tape.build();
    }
}

package dev.crossline.tape;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Reads uncompressed ITCH 5.0 from stdin and writes the trades to a tape, so the multi-gigabyte
 * download never has to touch the disk:
 *
 * <pre>curl -s $URL | gunzip | java -cp tape.jar dev.crossline.tape.ExtractTape day.tape</pre>
 */
public final class ExtractTape {
    private ExtractTape() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("usage: ExtractTape OUTPUT.tape < itch50-file");
            System.exit(2);
        }
        Tape.Builder builder = new Tape.Builder();
        ItchTradeDecoder decoder = new ItchTradeDecoder();
        // Nothing is filtered: odd lots are trades too, and more of them is more load for the replay.
        decoder.decode(System.in, (nanos, symbol, price, shares) -> builder.add(nanos, symbol, price));
        Tape tape = builder.build();
        if (tape.size() == 0) throw new IOException("no trades found, is the input ITCH 5.0?");
        tape.write(Path.of(args[0]));
        System.err.printf("%,d messages, %,d trades, %,d symbols%n", decoder.messages(), tape.size(), tape.symbolCount());
    }
}

package dev.crossline.tape;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TapeTest {

    @Test
    void survivesAFileRoundTrip(@TempDir Path dir) throws Exception {
        Tape.Builder builder = new Tape.Builder();
        for (int i = 0; i < 100_000; i++) builder.add(i * 10L, "S" + i % 40_000, 1_000 + i);
        Path file = dir.resolve("day.tape");
        builder.build().write(file);

        Tape tape = Tape.read(file);
        assertThat(tape.size()).isEqualTo(100_000);
        assertThat(tape.symbolCount()).isEqualTo(40_000); // past the range of a signed short
        assertThat(tape.symbolAt(39_999)).isEqualTo("S39999");
        assertThat(tape.priceAt(99_999)).isEqualTo(100_999);
        assertThat(tape.nanosAt(99_999)).isEqualTo(999_990);
    }

    @Test
    void cutsOutATimeRange() {
        Tape tape = new Tape.Builder().add(1, "A", 1).add(5, "A", 2).add(5, "B", 3).add(9, "A", 4).build();
        Tape cut = tape.between(5, 9);
        assertThat(cut.size()).isEqualTo(2);
        assertThat(cut.symbolAt(1)).isEqualTo("B");
        assertThat(tape.between(10, 20).size()).isZero();
    }

    @Test
    void refusesTradesOutOfOrder() {
        Tape.Builder builder = new Tape.Builder().add(5, "A", 1);
        assertThatThrownBy(() -> builder.add(4, "A", 1)).isInstanceOf(IllegalArgumentException.class);
    }
}

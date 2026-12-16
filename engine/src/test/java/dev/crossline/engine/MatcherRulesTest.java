package dev.crossline.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The alert rules, checked against every matcher. */
class MatcherRulesTest {

    static Stream<Supplier<AlertMatcher>> matchers() {
        return Stream.of(FullScanMatcher::new, SymbolScanMatcher::new, SortedMatcher::new);
    }

    private static Alert above(long id, long threshold) {
        return new Alert(id, "AAPL", Direction.ABOVE, threshold, 50, true, 0);
    }

    private static Alert below(long id, long threshold) {
        return new Alert(id, "AAPL", Direction.BELOW, threshold, 50, true, 0);
    }

    private static List<String> play(AlertMatcher matcher, long... prices) {
        List<String> log = new ArrayList<>();
        for (long price : prices) {
            matcher.onTrade("AAPL", price, new AlertMatcher.Listener() {
                @Override public void fired(Alert a, long p) { log.add("fire " + a.id() + "#" + a.firings() + "@" + p); }
                @Override public void rearmed(Alert a, long p) { log.add("arm " + a.id() + "@" + p); }
            });
        }
        return log;
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void firesWhenThePriceReachesTheThresholdExactly(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        m.add(above(1, 1000));
        m.add(below(2, 900));
        assertThat(play(m, 999, 901, 1000, 900)).containsExactly("fire 1#1@1000", "arm 1@900", "fire 2#1@900");
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void aPriceHoveringAroundTheThresholdFiresOnce(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        m.add(above(1, 1000));
        assertThat(play(m, 990, 1001, 999, 1002, 998, 1000, 951, 1003)).containsExactly("fire 1#1@1001");
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void firesAgainAfterMovingBackPastTheBand(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        m.add(above(1, 1000));
        m.add(below(2, 900));
        assertThat(play(m, 1000, 950, 1000)).containsExactly("fire 1#1@1000", "arm 1@950", "fire 1#2@1000");
        assertThat(play(m, 900, 949, 900, 950, 900))
                .containsExactlyInAnyOrder("arm 1@900", "fire 2#1@900", "arm 2@950", "fire 2#2@900");
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void aGapFiresEveryThresholdItJumpsOver(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        for (int i = 0; i < 5; i++) m.add(above(i, 1000 + i * 10));
        assertThat(play(m, 990, 1025)).containsExactlyInAnyOrder("fire 0#1@1025", "fire 1#1@1025", "fire 2#1@1025");
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void ignoresOtherSymbolsAndRemovedAlerts(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        m.add(new Alert(1, "MSFT", Direction.ABOVE, 1000, 50, true, 0));
        m.add(above(2, 1000));
        m.add(above(3, 1000));
        assertThat(m.remove(2)).isTrue();
        assertThat(m.remove(2)).isFalse();
        assertThat(m.size()).isEqualTo(2);
        assertThat(play(m, 1000)).containsExactly("fire 3#1@1000");
    }

    @ParameterizedTest
    @MethodSource("matchers")
    void anAlertRestoredAsWaitingArmsBeforeItFires(Supplier<AlertMatcher> matcher) {
        AlertMatcher m = matcher.get();
        m.add(new Alert(1, "AAPL", Direction.ABOVE, 1000, 50, false, 3));
        assertThat(play(m, 1010, 940, 1010)).containsExactly("arm 1@940", "fire 1#4@1010");
    }

    @org.junit.jupiter.api.Test
    void rejectsABandThatWouldLetOnePriceFireAndArm() {
        assertThatThrownBy(() -> new Alert(1, "AAPL", Direction.ABOVE, 1000, 0, true, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

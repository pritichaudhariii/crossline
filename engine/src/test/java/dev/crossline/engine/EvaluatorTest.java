package dev.crossline.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class EvaluatorTest {

    private static Trade trade(long price) {
        return new Trade("AAPL", price, 0, System.nanoTime());
    }

    @Test
    void appliesAlertChangesAndTradesInTheOrderTheyArrive() throws Exception {
        List<Transition> seen = new CopyOnWriteArrayList<>();
        Evaluator evaluator = new Evaluator(new SortedMatcher(), 16, seen::add, t -> {});
        evaluator.start();
        evaluator.onTrade(trade(1000));
        evaluator.add(new Alert(1, "AAPL", Direction.ABOVE, 1000, 50, true, 0));
        evaluator.onTrade(trade(1001));
        evaluator.onTrade(trade(940));
        evaluator.remove(1);
        evaluator.onTrade(trade(1002));
        evaluator.close();

        assertThat(seen).extracting(Transition::kind)
                .containsExactly(Transition.Kind.FIRED, Transition.Kind.REARMED);
        assertThat(seen.getFirst().eventId()).isEqualTo("1-1");
        assertThat(seen.getFirst().price()).isEqualTo(1001);
    }

    @Test
    void finishesQueuedTradesBeforeClosing() throws Exception {
        var evaluated = new java.util.concurrent.atomic.AtomicInteger();
        Evaluator evaluator = new Evaluator(new SortedMatcher(), 8, t -> {}, t -> evaluated.incrementAndGet());
        evaluator.start();
        for (int i = 0; i < 10_000; i++) evaluator.onTrade(trade(1000 + i));
        evaluator.close();
        assertThat(evaluated).hasValue(10_000);
    }

    @Test
    void aFailedEvaluatorRejectsTradesInsteadOfBlockingTheFeed() throws Exception {
        Evaluator evaluator = new Evaluator(new SortedMatcher(), 1, t -> {}, t -> {
            throw new IllegalStateException("boom");
        });
        evaluator.start();
        assertThatThrownBy(() -> {
            for (int i = 0; i < 10; i++) evaluator.onTrade(trade(1000));
        }).hasMessageContaining("evaluator has stopped");
        assertThat(evaluator.isAlive()).isFalse();
        assertThat(evaluator.failure()).hasMessage("boom");
    }
}

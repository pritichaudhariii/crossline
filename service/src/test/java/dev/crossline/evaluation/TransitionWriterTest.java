package dev.crossline.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.crossline.engine.Trade;
import dev.crossline.engine.Transition;
import dev.crossline.engine.Transition.Kind;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class TransitionWriterTest {

    /** Takes a random time per batch and fails now and then, as a database under pressure would. */
    @Test
    void keepsEachAlertsChangesInOrderAcrossThreadsAndFailures() throws Exception {
        Map<Long, List<Integer>> saved = new ConcurrentHashMap<>();
        AtomicInteger saves = new AtomicInteger();
        TransitionStore store = new TransitionStore(null) {
            @Override
            public void save(List<Transition> batch) throws SQLException {
                if (saves.incrementAndGet() % 10 == 0) throw new SQLException("connection lost");
                try {
                    Thread.sleep(ThreadLocalRandom.current().nextInt(5));
                } catch (InterruptedException e) {
                    throw new SQLException(e);
                }
                for (Transition t : batch) saved.computeIfAbsent(t.alertId(), k -> new CopyOnWriteArrayList<>()).add(t.firing());
            }
        };
        TransitionWriter writer = new TransitionWriter(store, (batch, at) -> {}, 4, 50);
        writer.start();
        for (int firing = 1; firing <= 100; firing++) {
            for (long alert = 0; alert < 40; alert++) {
                writer.submit(new Transition(Kind.FIRED, alert, firing, 1, new Trade("A", 1, 0, 0), 0));
            }
        }
        writer.close();

        assertThat(writer.backlog()).isZero();
        assertThat(saved).hasSize(40);
        assertThat(saved.values()).allSatisfy(firings -> assertThat(firings).hasSize(100).isSorted());
    }
}
